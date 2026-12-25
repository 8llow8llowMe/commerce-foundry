package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginCalculator;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.DateTimeException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** 조회와 계산만 수행하고 결과 확정과 알림은 작업 워커에 맡긴다. */
@RequiredArgsConstructor
public class ContributionMarginReportJobProcessor implements JobHandler {

    private static final String REQUEST_INVALID = "MARGIN_REQUEST_INVALID";
    private static final String COHORT_REJECTED = "MARGIN_COHORT_REJECTED";
    private static final String SOURCE_UNAVAILABLE = "MARGIN_SOURCE_UNAVAILABLE";
    private static final String SNAPSHOT_INVALID = "MARGIN_SNAPSHOT_INVALID";
    private static final ContributionMarginCalculator CALCULATOR = new ContributionMarginCalculator();

    private final VerifiedContributionMarginCohortPort source;
    private final ContributionMarginOrderCohortProcessor cohorts;
    private final ContributionMarginReportReadProcessor reportReads;
    private final ObjectMapper mapper;

    @Override
    public String type() {
        return ContributionMarginReportJob.TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.COST_READ;
    }

    @Override
    public String displayName() {
        return "공헌이익 리포트";
    }

    @Override
    public String failureNotice(String errorCode) {
        return switch (errorCode) {
            case REQUEST_INVALID -> "리포트의 요청 조건을 확인해 주세요.";
            case COHORT_REJECTED -> "승인 주문과 환불 근거의 완결성을 확인할 수 없습니다.";
            case SOURCE_UNAVAILABLE -> "리포트 원천 자료를 일시적으로 조회할 수 없습니다.";
            case SNAPSHOT_INVALID -> "계산 결과를 리포트로 저장할 수 없습니다.";
            default -> null;
        };
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        Query query = readQuery(execution);
        execution.checkpoint(10, "승인 주문과 환불 근거를 확인하고 있습니다.");
        var orders = loadOrders(execution, query);
        execution.checkpoint(75, "통화별 공헌이익을 계산하고 있습니다.");
        try {
            var result = CALCULATOR.calculate(orders);
            String json = mapper.writeValueAsString(ContributionMarginReportSnapshot.capture(execution.jobId(), query, result));
            // 조회 때와 같은 v1 계약을 통과한 결과만 워커에 넘긴다.
            reportReads.read(execution.jobId(), execution.startedAt(), execution.payloadJson(), json);
            execution.checkpoint(95, "계산 결과를 확인했습니다.");
            return new JobOutcome(json);
        } catch (ContributionMarginReportException | JacksonException | IllegalArgumentException | ArithmeticException invalid) {
            throw new JobExecutionException(SNAPSHOT_INVALID, false);
        }
    }

    private Query readQuery(JobExecution execution) {
        try {
            Query query = reportReads.readRequest(execution.payloadJson());
            if (query.to().isAfter(execution.startedAt())) {
                throw new IllegalArgumentException("승인 기간이 아직 끝나지 않았습니다.");
            }
            return query;
        } catch (ContributionMarginReportException | JacksonException | IllegalArgumentException | DateTimeException invalid) {
            throw new JobExecutionException(REQUEST_INVALID, false);
        }
    }

    private List<ContributionMarginOrder> loadOrders(JobExecution execution, Query query) {
        try {
            return cohorts.loadForReport(query, source.load(execution.jobId(), query),
                () -> execution.checkpoint(45, "원가와 수수료를 조회하고 있습니다."));
        } catch (ContributionMarginSourceFailure failure) {
            if (failure.kind() == Kind.UNAVAILABLE) {
                throw new JobExecutionException(SOURCE_UNAVAILABLE, true);
            }
            throw new JobExecutionException(COHORT_REJECTED, false);
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            throw new JobExecutionException(COHORT_REJECTED, false);
        }
    }
}
