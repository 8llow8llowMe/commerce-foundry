package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantJobSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import com.commercefoundry.global.properties.AssistantSalesInquiryProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 매출 문장 문의 처리기 {@code ASSISTANT_SALES_INQUIRY} ({@code operations-assistant.md} "매출 문장 문의"). 접수 플래그와 무관하게 항상 등록한다 —
 * 켜기 전에 같은 Kafka 그룹의 모든 작업자가 이 종류를 처리할 수 있어야 한다.
 *
 * <p>요청자의 현재 {@code REPORT_READ} · 플래그 · 모델 유무를 확인한 뒤에만 모델을 한 번 부르고, 모델이 고른 집계를 서버가 읽어 답을 만든다.
 * 모델 호출은 두 읽기 트랜잭션 사이라 커넥션을 잡지 않는다. 질문 문장은 진행 문구 · 오류에 싣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class AssistantSalesInquiryJobProcessor implements JobHandler {

    public static final String JOB_TYPE = JobRequesterAccess.ASSISTANT_SALES_INQUIRY;
    static final String ACCESS_DENIED = "ASSISTANT_SALES_ACCESS_DENIED";
    static final String ACCESS_UNAVAILABLE = "ASSISTANT_SALES_ACCESS_UNAVAILABLE";
    static final String DISABLED = "ASSISTANT_INQUIRY_DISABLED";
    static final String MODEL_ABSENT = "ASSISTANT_INQUIRY_MODEL_ABSENT";
    static final String PAYLOAD_INVALID = "ASSISTANT_INQUIRY_PAYLOAD_INVALID";
    static final String SOURCE_UNAVAILABLE = "ASSISTANT_INQUIRY_SOURCE_UNAVAILABLE";

    /**
     * 시도 횟수 상한 — 첫 실행 포함 2회. 모델 비용이 드는 짧은 조회라 한 번만 다시 시도하고, 운영자는 새 질문으로 다시 묻는다.
     * 인스턴스마다 하나씩 실행해 문의만으로는 실행 칸을 하나만 쓴다. 인스턴스의 칸 수({@code operations.jobs.worker.concurrency})가 2 라서
     * 탐지 결과 설명처럼 하나씩 도는 다른 종류와 겹치면 칸이 모두 차고, 그동안 리포트 · 정산 대조는 기다린다.
     */
    private static final JobHandlerOptions OPTIONS = new JobHandlerOptions(null, 2, null, 1);

    private final AssistantSalesInquiryProperties properties;
    private final AssistantJobSourceFacade source;
    private final AssistantSalesQuestionExecutionAccessPort access;
    private final Optional<AssistantModelProcessor> model;
    private final AssistantSalesInquiryAnswerProcessor answers;
    private final AssistantSalesInquiryStorageProcessor storage;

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
        return "매출 문장 문의";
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
            case ACCESS_DENIED -> "매출을 볼 권한이 없어 답하지 않았습니다.";
            case ACCESS_UNAVAILABLE -> "권한을 확인하지 못했습니다. 잠시 후 새로 질문해 주세요.";
            case DISABLED, MODEL_ABSENT -> "지금은 문장으로 묻는 매출 질문에 답할 수 없습니다. 담당자에게 문의해 주세요.";
            case SOURCE_UNAVAILABLE -> "매출 기록을 읽지 못했습니다. 잠시 후 새로 질문해 주세요.";
            case "ASSISTANT_AI_BUDGET_EXCEEDED" -> "이번 달 AI 사용 한도에 도달해 답하지 못했습니다. 담당자에게 문의해 주세요.";
            case "ASSISTANT_AI_UNAVAILABLE" -> "AI 서비스에 연결하지 못했습니다. 잠시 후 새로 질문해 주세요.";
            case "ASSISTANT_AI_INVALID_INTERPRETATION" -> "질문을 해석하지 못했습니다. 표현을 바꿔 다시 질문해 주세요.";
            // 질문 거절뿐 아니라 키 · 설정 오류도 이 코드로 온다
            case "ASSISTANT_AI_REJECTED" -> "AI 서비스가 질문을 처리하지 않았습니다. 표현을 바꿔 다시 질문하고, 계속되면 담당자에게 문의해 주세요.";
            default -> null;
        };
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        execution.checkpoint(10, "질문을 확인하는 중");
        requireReportRead(source.runningRequester(execution, JOB_TYPE));
        if (!properties.enabled()) {
            throw new JobExecutionException(DISABLED, false);
        }
        // 작업자마다 프로필이 다른 배포에서만 생긴다 — 다음 시도는 모델이 있는 작업자가 받을 수 있다
        var interpreter = model.orElseThrow(() -> new JobExecutionException(MODEL_ABSENT, true));
        var input = storage.readInput(execution.payloadJson()).orElseThrow(() -> new JobExecutionException(PAYLOAD_INVALID, false));

        execution.checkpoint(30, "질문을 해석하는 중");
        var plan = answers.plan(interpreter.interpretSalesQuestion(input.question(), input.askedOn(), execution), input.askedOn(), input.zone());
        if (plan.unsupported() != null) {
            return new JobOutcome(storage.writeAnswer(plan.unsupported()));
        }
        execution.checkpoint(70, "매출 기록을 읽는 중");
        return new JobOutcome(storage.writeAnswer(answers.answer(plan, readTotals(plan))));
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

    private SalesRangeTotals readTotals(AssistantSalesInquiryAnswerProcessor.Plan plan) {
        var period = plan.period();
        try {
            return source.readSalesTotals(period.startDate(), period.endDate(), period.zone());
        } catch (RuntimeException exception) {
            // 원문은 남기지 않고 원인을 찾을 예외 종류만 작업 행에 남긴다
            throw new JobExecutionException(SOURCE_UNAVAILABLE, true, exception.getClass().getSimpleName());
        }
    }
}
