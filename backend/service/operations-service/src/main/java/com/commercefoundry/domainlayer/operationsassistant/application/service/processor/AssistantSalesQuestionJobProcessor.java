package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionFacade.JOB_TYPE;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantSalesQuestionExecutionAccessPort;
import com.commercefoundry.domainlayer.operationsassistant.application.service.AssistantSalesQuestionSourceFacade;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;

/** 접수 릴리스 전 합성 구성에서 명시적으로 연결하는 순매출 질문 처리기. */
@RequiredArgsConstructor
public final class AssistantSalesQuestionJobProcessor implements JobHandler {

    private final AssistantSalesQuestionSourceFacade source;
    private final AssistantSalesQuestionExecutionAccessPort access;
    private final JobHandlerOptions options;

    @Override
    public String type() {
        return JOB_TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.REPORT_READ;
    }

    @Override
    public JobHandlerOptions options() {
        return options;
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        long requesterId = source.executionRequester(execution);
        return source.observeQuestion(execution, requesterId, checkAccess(requesterId));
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
