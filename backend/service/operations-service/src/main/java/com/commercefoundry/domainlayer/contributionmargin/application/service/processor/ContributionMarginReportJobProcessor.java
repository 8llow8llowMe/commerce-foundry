package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginCalculator;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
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

    /** 코호트를 확인하는 동안의 진행 표시. 증거를 고정할 때의 heartbeat도 같은 값을 쓴다. */
    public static final int COHORT_PROGRESS_PERCENT = 10;
    public static final String COHORT_PROGRESS_MESSAGE = "승인 주문과 환불 근거를 확인하고 있습니다.";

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
            case COHORT_REJECTED -> "승인 주문과 환불 근거의 완결성을 확인할 수 없습니다. 승인이 " + ContributionMarginOrderCohortSourcePort.MAX_APPROVALS
                + "건을 넘거나 주문 상품이 많으면 기간을 나누고, 방금 끝난 기간이면 잠시 뒤 다시 만들어 주세요.";
            case SOURCE_UNAVAILABLE -> "리포트 원천 자료를 일시적으로 조회할 수 없습니다.";
            case SNAPSHOT_INVALID -> "계산 결과를 리포트로 저장할 수 없습니다.";
            default -> null;
        };
    }

    /** 상한에 가까운 증거 본문(4MiB)을 여러 번 해석하므로 한 인스턴스에서 하나씩만 돌린다. */
    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, null, null, 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        Query query = readQuery(execution);
        checkpointCohort(execution);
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

    private static ContributionMarginReportAttempt attempt(JobExecution execution) {
        return new ContributionMarginReportAttempt(execution.jobId(), execution.workerId(), execution.attempt(), execution.payloadJson(),
            () -> checkpointCohort(execution));
    }

    private static void checkpointCohort(JobExecution execution) {
        execution.checkpoint(COHORT_PROGRESS_PERCENT, COHORT_PROGRESS_MESSAGE);
    }

    private List<ContributionMarginOrder> loadOrders(JobExecution execution, Query query) {
        try {
            return cohorts.loadForReport(query, source.load(attempt(execution), query),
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
