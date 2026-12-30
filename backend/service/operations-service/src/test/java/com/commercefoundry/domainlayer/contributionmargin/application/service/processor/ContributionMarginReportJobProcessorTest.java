package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException.Reason;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ContributionMarginReportJobProcessorTest {

    private static final Query QUERY = new Query(Instant.parse("2026-05-01T00:00:00Z"), Instant.parse("2026-06-01T00:00:00Z"), CurrencyCode.KRW);
    private static final String PAYLOAD = "{\"version\":1}";

    @ParameterizedTest
    @EnumSource(Reason.class)
    @DisplayName("포트에 넘긴 checkpoint는 실제 실행의 checkpoint이고, 그 중단 신호는 바뀌지 않고 워커까지 나간다")
    void passesTheCheckpointOfThisExecutionToThePort(Reason reason) {
        var stopped = new JobCancelledException(reason);
        var execution = mock(JobExecution.class);
        when(execution.jobId()).thenReturn(36_230L);
        when(execution.workerId()).thenReturn("synthetic-worker");
        when(execution.attempt()).thenReturn(2);
        when(execution.payloadJson()).thenReturn(PAYLOAD);
        when(execution.startedAt()).thenReturn(QUERY.to());
        // 원천을 읽기 전의 첫 확인은 지나가고, 포트가 부를 때 멈춤 신호가 온다.
        doNothing().doThrow(stopped).when(execution)
            .checkpoint(ContributionMarginReportJobProcessor.COHORT_PROGRESS_PERCENT, ContributionMarginReportJobProcessor.COHORT_PROGRESS_MESSAGE);
        var reads = mock(ContributionMarginReportReadProcessor.class);
        when(reads.readRequest(any())).thenReturn(QUERY);
        var cohorts = mock(ContributionMarginOrderCohortProcessor.class);
        VerifiedContributionMarginCohortPort port = (attempt, query) -> {
            assertThat(query).isEqualTo(QUERY);
            assertThat(attempt.workerId()).isEqualTo("synthetic-worker");
            assertThat(attempt.payloadJson()).isEqualTo(PAYLOAD);
            assertThat(attempt).hasToString("ContributionMarginReportAttempt[jobId=36230, number=2]");
            attempt.checkpoint().run();
            throw new AssertionError("멈춤 신호를 받은 뒤에는 계속하지 않는다");
        };

        assertThatThrownBy(() -> new ContributionMarginReportJobProcessor(port, cohorts, reads, null).execute(execution)).isSameAs(stopped);

        verify(execution, times(2))
            .checkpoint(ContributionMarginReportJobProcessor.COHORT_PROGRESS_PERCENT, ContributionMarginReportJobProcessor.COHORT_PROGRESS_MESSAGE);
        verifyNoInteractions(cohorts);
    }

    @Test
    @DisplayName("한 인스턴스에서 하나씩만 실행하고 lease·재시도·실행 상한은 작업 기본값을 쓴다")
    void limitsOnlyTheConcurrencyPerInstance() {
        assertThat(new ContributionMarginReportJobProcessor(null, null, null, null).options()).isEqualTo(new JobHandlerOptions(null, null, null, 1));
    }

    @Test
    @DisplayName("코호트 거절 안내는 완결성 확인 불가를 알리고 승인 상한을 단서로 덧붙인다")
    void explainsTheApprovalLimitWithoutBlamingIt() {
        assertThat(new ContributionMarginReportJobProcessor(null, null, null, null).failureNotice("MARGIN_COHORT_REJECTED"))
            .isEqualTo("승인 주문과 환불 근거의 완결성을 확인할 수 없습니다. 승인이 1000건을 넘거나 주문 상품이 많으면 기간을 나누고, "
                + "방금 끝난 기간이면 잠시 뒤 다시 만들어 주세요.");
    }
}
