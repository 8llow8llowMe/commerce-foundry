package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort.Task;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantJobSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.global.properties.AssistantFindingExplanationProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탐지 결과 설명 처리기 {@code ASSISTANT_FINDING_EXPLANATION} ({@code operations-assistant.md} "탐지 결과 설명"). 접수 플래그와 무관하게 항상 등록한다 —
 * 켜기 전에 같은 Kafka 그룹의 모든 작업자가 이 종류를 처리할 수 있어야 한다.
 *
 * <p>저장된 결과의 건수와 마지막 스캔의 상태만 읽어 서버가 문장을 만들고, 모델은 그 가운데 보여 줄 문장을 고르기만 한다. 결과가 없으면 모델을 부르지 않는다.
 * 모델 호출은 읽기 트랜잭션이 끝난 뒤라 커넥션을 잡지 않는다. 정기 스캔 · 알림 · 탐지 결과 목록은 이 처리기를 부르지 않으므로 AI 장애나 한도 초과의 영향을 받지 않는다.
 *
 * <p>실행 때는 {@code REPORT_READ} 만 다시 확인한다. 종류별 권한은 조회할 때 다시 본다 — 여기서 보내고 저장하는 값은 건수와 설정값뿐이다.
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingExplanationJobProcessor implements JobHandler {

    public static final String JOB_TYPE = JobRequesterAccess.ASSISTANT_FINDING_EXPLANATION;
    static final String ACCESS_DENIED = "ASSISTANT_SALES_ACCESS_DENIED";
    static final String ACCESS_UNAVAILABLE = "ASSISTANT_SALES_ACCESS_UNAVAILABLE";
    static final String DISABLED = "ASSISTANT_EXPLAIN_DISABLED";
    static final String MODEL_ABSENT = "ASSISTANT_EXPLAIN_MODEL_ABSENT";
    static final String PAYLOAD_INVALID = "ASSISTANT_EXPLAIN_PAYLOAD_INVALID";
    static final String TYPE_DISABLED = "ASSISTANT_EXPLAIN_TYPE_DISABLED";
    static final String SOURCE_UNAVAILABLE = "ASSISTANT_EXPLAIN_SOURCE_UNAVAILABLE";

    /**
     * 첫 실행 포함 2회까지, 인스턴스마다 하나씩 실행해 설명만으로는 실행 칸을 하나만 쓴다. 인스턴스의 칸 수({@code operations.jobs.worker.concurrency})가
     * 2 라서 매출 문장 문의처럼 하나씩 도는 다른 종류와 겹치면 칸이 모두 차고, 그동안 리포트 · 정산 대조는 기다린다.
     */
    private static final JobHandlerOptions OPTIONS = new JobHandlerOptions(null, 2, null, 1);

    private final AssistantFindingExplanationProperties properties;
    private final AssistantFindingTypePolicy findingTypes;
    private final AssistantJobSourceFacade source;
    private final AssistantSalesQuestionExecutionAccessPort access;
    private final Optional<AssistantModelProcessor> model;
    private final AssistantFindingExplanationFactProcessor facts;
    private final AssistantFindingExplanationStorageProcessor storage;
    private final Clock clock;

    /** 이 인스턴스에서 모델을 부를 수 있는가 ({@code assistant-openai} 프로필). 접수가 작업을 만들기 전에 묻는다. */
    public boolean modelAvailable() {
        return model.isPresent();
    }

    @Override
    public String type() {
        return JOB_TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.REPORT_READ;
    }

    @Override
    public String displayName() {
        return "탐지 결과 설명";
    }

    @Override
    public JobHandlerOptions options() {
        return OPTIONS;
    }

    @Override
    public String failureNotice(String errorCode) {
        if (errorCode == null) {
            return null;
        }
        return switch (errorCode) {
            case ACCESS_DENIED -> "설명을 볼 권한이 없어 만들지 않았습니다.";
            case ACCESS_UNAVAILABLE -> "권한을 확인하지 못했습니다. 잠시 후 다시 요청해 주세요.";
            case DISABLED, MODEL_ABSENT -> "지금은 탐지 결과 설명을 만들 수 없습니다. 탐지 결과 목록은 그대로 볼 수 있습니다. 담당자에게 문의해 주세요.";
            case TYPE_DISABLED -> "지금은 사용하지 않는 탐지라 설명을 만들지 않았습니다.";
            case SOURCE_UNAVAILABLE -> "탐지 결과를 읽지 못했습니다. 잠시 후 다시 요청해 주세요.";
            case "ASSISTANT_AI_BUDGET_EXCEEDED" -> "이번 달 AI 사용 한도에 도달해 설명을 만들지 못했습니다. 탐지 결과 목록은 그대로 볼 수 있습니다. 담당자에게 문의해 주세요.";
            case "ASSISTANT_AI_UNAVAILABLE" -> "AI 서비스에 연결하지 못했습니다. 잠시 후 다시 요청해 주세요.";
            case "ASSISTANT_AI_INVALID_CLASSIFICATION", "ASSISTANT_AI_INVALID_SELECTION" ->
                "AI 서비스의 답을 확인하지 못했습니다. 다시 요청하고, 계속되면 담당자에게 문의해 주세요.";
            // 요청 거절뿐 아니라 키 · 설정 오류도 이 코드로 온다
            case "ASSISTANT_AI_REJECTED" -> "AI 서비스가 요청을 처리하지 않았습니다. 다시 요청하고, 계속되면 담당자에게 문의해 주세요.";
            default -> null;
        };
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        execution.checkpoint(10, "요청을 확인하는 중");
        requireReportRead(source.runningRequester(execution, JOB_TYPE));
        if (!properties.enabled()) {
            throw new JobExecutionException(DISABLED, false);
        }
        var type = storage.readInput(execution.payloadJson()).orElseThrow(() -> new JobExecutionException(PAYLOAD_INVALID, false));
        // 꺼진 탐지의 결과는 닫히지 않고 남으므로 지금 확인할 일로 설명하지 않는다 — 목록도 같은 판정으로 숨긴다
        if (!findingTypes.enabled(type)) {
            throw new JobExecutionException(TYPE_DISABLED, false);
        }

        execution.checkpoint(30, "탐지 결과를 세는 중");
        var countedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var snapshot = readOpenFindings(type);
        if (snapshot.counts().total() == 0) {
            return new JobOutcome(storage.writeExplanation(facts.withoutSelection(type, countedAt, snapshot)));
        }
        // 작업자마다 프로필이 다른 배포에서만 생긴다 — 다음 시도는 모델이 있는 작업자가 받을 수 있다
        var selector = model.orElseThrow(() -> new JobExecutionException(MODEL_ABSENT, true));
        execution.checkpoint(50, "보여 줄 설명을 고르는 중");
        var candidates = facts.candidates(type, snapshot.counts());
        var selectedIds = selector.select(Task.SIMPLE_SUMMARY, facts.facts(candidates), execution);
        return new JobOutcome(storage.writeExplanation(facts.withSelection(type, countedAt, snapshot, candidates, selectedIds)));
    }

    private void requireReportRead(long requesterId) {
        AssistantSalesQuestionExecutionAccess current;
        try {
            current = access.checkReportRead(requesterId);
        } catch (RuntimeException exception) {
            // 권한 원천의 응답이나 예외 원문을 Job 로그와 오류에 전달하지 않는다
            current = AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
        }
        if (current == AssistantSalesQuestionExecutionAccess.DENIED) {
            throw new JobExecutionException(ACCESS_DENIED, false);
        }
        if (current != AssistantSalesQuestionExecutionAccess.GRANTED) {
            throw new JobExecutionException(ACCESS_UNAVAILABLE, true);
        }
    }

    private AssistantFindingOpenSnapshot readOpenFindings(AssistantFindingType type) {
        try {
            return source.readOpenFindings(type);
        } catch (RuntimeException exception) {
            // 원문은 남기지 않고 원인을 찾을 예외 종류만 작업 행에 남긴다
            throw new JobExecutionException(SOURCE_UNAVAILABLE, true, exception.getClass().getSimpleName());
        }
    }
}
