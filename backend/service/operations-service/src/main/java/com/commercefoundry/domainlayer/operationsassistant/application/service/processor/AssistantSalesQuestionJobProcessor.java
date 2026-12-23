package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 순매출 질문 처리기 {@code ASSISTANT_SALES_QUESTION} ({@code operations-assistant.md}). 접수 플래그와 무관하게 항상 등록한다 —
 * 플래그가 꺼져 있으면 질문 행이 생기지 않아 실행할 것이 없고, 켜기 전에 같은 Kafka 그룹의 모든 워커가 이 종류를 처리할 수 있어야 한다.
 *
 * <p>각 시도에서 저장 작업의 요청자를 읽고, 읽기 트랜잭션이 끝난 뒤 그 요청자의 현재 {@code REPORT_READ} 를 확인한 다음 원천 매출 리포트 작업을 관측한다.
 */
@Component
@RequiredArgsConstructor
public class AssistantSalesQuestionJobProcessor implements JobHandler {

    /**
     * 시도 횟수 상한 — 첫 실행 포함 2회. 저장소 장애 · 권한 원천 확인 불가는 한 번만 다시 시도한다. 질문은 이미 만든 원천 리포트를 읽는 짧은 관측이라
     * 엔진 기본(3회)보다 짧게 끝내고, 운영자는 같은 키 재요청이나 새 질문으로 다시 묻는다. lease · 실행 상한 · 동시 실행은 엔진 기본값이다.
     */
    private static final JobHandlerOptions OPTIONS = new JobHandlerOptions(null, 2, null, null);

    private final AssistantSalesQuestionSourceFacade source;
    private final AssistantSalesQuestionExecutionAccessPort access;
    private final Optional<AssistantModelProcessor> model;
    private final ObjectMapper mapper;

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
        return "매출 질문 확인";
    }

    @Override
    public JobHandlerOptions options() {
        return OPTIONS;
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        long requesterId = source.executionRequester(execution);
        var observed = source.observeQuestion(execution, requesterId, checkAccess(requesterId));
        var evidence = observed.evidence();
        if (model.isEmpty() || evidence == null || evidence.status() != AssistantSalesQuestionEvidence.Status.AVAILABLE) {
            execution.checkpoint(90, "연결된 매출 리포트를 확인했습니다.");
            return JobOutcome.empty();
        }
        execution.checkpoint(50, "확인된 매출 근거를 검토하는 중");
        var factIds = model.get().selectSalesFacts(evidence, execution);
        execution.checkpoint(90, "연결된 매출 리포트를 확인했습니다.");
        return new JobOutcome(mapper.writeValueAsString(factIds));
    }

    private AssistantSalesQuestionExecutionAccess checkAccess(long requesterId) {
        try {
            return access.checkReportRead(requesterId);
        } catch (RuntimeException exception) {
            // 권한 원천의 응답이나 예외 원문을 Job 로그와 오류에 전달하지 않는다.
            return AssistantSalesQuestionExecutionAccess.UNAVAILABLE;
        }
    }
}
