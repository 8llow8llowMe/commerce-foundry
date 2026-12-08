package com.commercefoundry.domainlayer.salesreport.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter.SalesReportAdminPresenter;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportObservationRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAdminProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportObservationProcessor;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

class SalesReportObservationAdminFacadeTest {

    // UTC는 일요일이지만 매장 시간대는 월요일 00:05다.
    private final Clock clock = Clock.fixed(Instant.parse("2026-03-01T15:05:00Z"), ZoneOffset.UTC);
    private final SalesReportObservationRepositoryPort reports = mock(SalesReportObservationRepositoryPort.class);
    private final JobSystemObservationReadProcessor jobs = mock(JobSystemObservationReadProcessor.class);
    private final SalesReportObservationAdminFacade facade = new SalesReportObservationAdminFacade(
        new SalesReportAdminProcessor(new SalesReportProperties(false, ZoneId.of("Asia/Seoul"), 1, false), new ObjectMapper(), clock),
        new SalesReportObservationProcessor(reports, new ObjectMapper()), jobs, new SalesReportAdminPresenter());

    @ParameterizedTest
    @CsvSource(nullValues = "omitted", value = {
        "DAILY, omitted, 2026-03-01, 2026-03-01",
        "WEEKLY, omitted, 2026-02-23, 2026-03-01",
        "MONTHLY, omitted, 2026-02-01, 2026-02-28",
        "DAILY, 2024-02-29, 2024-02-29, 2024-02-29",
        "WEEKLY, 2024-02-29, 2024-02-26, 2024-03-03",
        "MONTHLY, 2024-02-29, 2024-02-01, 2024-02-29"
    })
    void resolvesCompletedStorePeriodsWhileGenerationIsDisabled(SalesReportPeriodUnit unit, String date, String start, String end) {
        var observed = facade.observe(unit, date == null ? null : LocalDate.parse(date));

        assertThat(observed.periodType().code()).isEqualTo(unit.name());
        assertThat(observed.startDate()).isEqualTo(LocalDate.parse(start));
        assertThat(observed.endDate()).isEqualTo(LocalDate.parse(end));
        assertThat(observed.status().code()).isEqualTo("NOT_RUN");
    }

    @ParameterizedTest
    @CsvSource({
        "DAILY, 2026-03-02",
        "WEEKLY, 2026-03-02",
        "MONTHLY, 2026-03-01",
        "WEEKLY, +999999999-12-31"
    })
    void rejectsUnfinishedPeriodsBeforeReadingRecords(SalesReportPeriodUnit unit, String date) {
        assertThatThrownBy(() -> facade.observe(unit, LocalDate.parse(date)))
            .isInstanceOfSatisfying(SalesReportException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(SalesReportErrorCode.PERIOD_NOT_FINISHED));
        verifyNoInteractions(reports, jobs);
    }
}
