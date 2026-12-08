package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportObservationInfo.Status;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportObservationRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

class SalesReportObservationProcessorTest {

    private static final String SOURCE_UNAVAILABLE = "SALES_REPORT_SOURCE_UNAVAILABLE";
    private static final SalesReportPeriod WEEK = SalesReportPeriod.containing(SalesReportPeriod.Type.WEEKLY, LocalDate.of(2026, 11, 4));

    private final SalesReportObservationProcessor processor = new SalesReportObservationProcessor(
        mock(SalesReportObservationRepositoryPort.class), new ObjectMapper());

    @ParameterizedTest
    @CsvSource({"QUEUED, 2026-11-02", "RUNNING, 2026-11-04", "FAILED, 2026-11-08"})
    void recognizesRetainedFailureOnlyOnStrictDateInsideClosedRange(JobStatus status, String date) {
        var job = new JobSystemObservation(41L, status, SOURCE_UNAVAILABLE, "salesDate=" + date, null);

        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(job))).hasValueSatisfying(observation -> {
            assertThat(observation.status()).isEqualTo(Status.SOURCE_UNAVAILABLE);
            assertThat(observation.jobId()).isEqualTo(41L);
            assertThat(observation.sourceFailureDate()).isEqualTo(LocalDate.parse(date));
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-01",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-09",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-4",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-02-30",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-04 extra",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | ' salesDate=2026-11-04'",
        "FAILED | SALES_REPORT_SOURCE_UNAVAILABLE | ",
        "FAILED | SALES_REPORT_SOURCE_REJECTED | salesDate=2026-11-04",
        "FAILED | | salesDate=2026-11-04",
        "CANCELLED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-04",
        "SUCCEEDED | SALES_REPORT_SOURCE_UNAVAILABLE | salesDate=2026-11-04"
    })
    void excludesUnrelatedMalformedOrInactiveFailureEvidence(JobStatus status, String errorCode, String message) {
        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(new JobSystemObservation(41L, status, errorCode, message, null)))).isEmpty();
    }

    @Test
    void newerSuccessfulRangeResolvesOnlyTheOlderFailuresWithinThatRange() {
        var succeeded = new JobSystemObservation(43L, JobStatus.SUCCEEDED, null, null,
            "{\"fromDate\":\"2026-11-02\",\"toDate\":\"2026-11-04\",\"processedDays\":3}");
        var resolved = new JobSystemObservation(42L, JobStatus.FAILED, SOURCE_UNAVAILABLE, "salesDate=2026-11-04", null);
        var unresolved = new JobSystemObservation(41L, JobStatus.FAILED, SOURCE_UNAVAILABLE, "salesDate=2026-11-05", null);

        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(succeeded, resolved))).isEmpty();
        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(succeeded, resolved, unresolved)))
            .hasValueSatisfying(observation -> assertThat(observation.jobId()).isEqualTo(41L));
        var laterFailure = new JobSystemObservation(44L, JobStatus.FAILED, SOURCE_UNAVAILABLE, "salesDate=2026-11-04", null);
        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(laterFailure, succeeded, resolved, unresolved)))
            .hasValueSatisfying(observation -> assertThat(observation.jobId()).isEqualTo(44L));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "invalid JSON",
        "{}",
        "{\"fromDate\":\"2026-11-05\",\"toDate\":\"2026-11-04\",\"processedDays\":1}",
        "{\"fromDate\":\"2026-11-04\",\"toDate\":\"2026-11-04\",\"processedDays\":2}",
        "{\"fromDate\":\"2026-11-04\",\"toDate\":\"2026-11-04\",\"processedDays\":1.0}",
        "{\"fromDate\":\"2026-11-04\",\"toDate\":\"2026-11-04\",\"processedDays\":\"1\"}",
        "{\"fromDate\":\"2026-11-04Z\",\"toDate\":\"2026-11-04\",\"processedDays\":1}",
        "{\"fromDate\":\"2026-09-01\",\"toDate\":\"2026-11-04\",\"processedDays\":65}"
    })
    void malformedSuccessResultDoesNotResolveFailure(String result) {
        var succeeded = new JobSystemObservation(42L, JobStatus.SUCCEEDED, null, null, result);
        var failure = new JobSystemObservation(41L, JobStatus.FAILED, SOURCE_UNAVAILABLE, "salesDate=2026-11-04", null);
        assertThat(processor.findUnresolvedSourceFailure(WEEK, List.of(succeeded, failure)))
            .hasValueSatisfying(observation -> assertThat(observation.jobId()).isEqualTo(41L));
    }

    @ParameterizedTest
    @CsvSource({
        "QUEUED, IN_PROGRESS",
        "RUNNING, IN_PROGRESS",
        "SUCCEEDED, FINISHED_WITHOUT_REPORT",
        "FAILED, FINISHED_WITHOUT_REPORT",
        "CANCELLED, FINISHED_WITHOUT_REPORT"
    })
    void classifiesAllFixedScheduleJobStates(JobStatus status, Status expected) {
        var observation = processor.classifyScheduledJob(WEEK, Optional.of(new JobSystemObservation(123L, status, null, null, null)));
        assertThat(observation.status()).isEqualTo(expected);
        assertThat(observation.jobId()).isEqualTo(123L);
    }
}
