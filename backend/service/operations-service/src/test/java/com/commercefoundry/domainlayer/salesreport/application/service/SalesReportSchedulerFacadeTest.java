package com.commercefoundry.domainlayer.salesreport.application.service;

import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.DAILY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.MONTHLY;
import static com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod.Type.WEEKLY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase.Outcome;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportTriggerProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.properties.SalesReportScheduleProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class SalesReportSchedulerFacadeTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final SalesReportProperties SALES_REPORT = new SalesReportProperties(true, SEOUL, null, false);
    private static final SalesReportScheduleProperties SCHEDULE = new SalesReportScheduleProperties(
        true, Duration.ofMinutes(1), Duration.ofMinutes(1), LocalTime.of(7, 0), LocalTime.of(7, 30), LocalTime.of(8, 0)
    );

    private final JobSchedulePlannerProcessor jobPlanner = mock(JobSchedulePlannerProcessor.class);
    private SalesReportTriggerProcessor trigger;

    // 2026-06-01 은 월요일이자 월초다 — 세 단위의 경계가 같은 날에 모인다
    @ParameterizedTest(name = "{0} {1} KST → 기준 {2}, 기간 {3} ~ {4}")
    @CsvSource({
        "DAILY, 06:59, 2026-05-31, 2026-05-30, 2026-05-30",
        "DAILY, 07:00, 2026-06-01, 2026-05-31, 2026-05-31",
        "WEEKLY, 07:29, 2026-05-31, 2026-05-18, 2026-05-24",
        "WEEKLY, 07:30, 2026-06-01, 2026-05-25, 2026-05-31",
        "MONTHLY, 07:59, 2026-05-31, 2026-04-01, 2026-04-30",
        "MONTHLY, 08:00, 2026-06-01, 2026-05-01, 2026-05-31"
    })
    @DisplayName("단위 시각 전에는 어제, 시각부터는 오늘의 매장 자정을 기준 시각으로 넘겨 그 직전 완료 기간을 날짜 고정으로 등록한다")
    void choosesTheReferenceDateByTheUnitTime(
        SalesReportPeriod.Type type, LocalTime localTime, LocalDate referenceDate, LocalDate start, LocalDate end
    ) {
        when(jobPlanner.registerOnce(any())).thenReturn(Optional.of(true));

        List<Outcome> outcomes = facadeAt(LocalDateTime.of(LocalDate.of(2026, 6, 1), localTime)).registerDue();

        Instant expectedReferenceAt = referenceDate.atStartOfDay(SEOUL).toInstant();
        verify(trigger).scheduledRequest(expectedReferenceAt, type);
        Outcome outcome = outcomes.get(type.ordinal());
        assertThat(outcome.period()).isEqualTo(new SalesReportPeriod(type, start, end));
        assertThat(outcome.registration()).isEqualTo(Registration.REGISTERED);
        assertThat(outcome.failure()).isNull();

        String dedupKey = "sales-report:scheduled:" + type + ":" + start;
        ArgumentCaptor<JobRequest> request = ArgumentCaptor.forClass(JobRequest.class);
        verify(jobPlanner, times(3)).registerOnce(request.capture());
        JobRequest registered = request.getAllValues().get(type.ordinal());
        assertThat(registered.type()).isEqualTo(SalesReportJobProcessor.TYPE);
        assertThat(registered.dedupKey()).isEqualTo(dedupKey);
        assertThat(registered.payloadJson()).isEqualTo("{\"period\":\"" + type + "\",\"date\":\"" + start + "\"}");
        assertThat(registered.requestedByMemberId()).isNull();
    }

    @Test
    @DisplayName("평일 낮에는 일간만 어제이고 주간 · 월간은 이미 지난 기간을 다시 보아 중복 방지 키가 막는다")
    void midWeekKeepsTheLatestFinishedPeriods() {
        when(jobPlanner.registerOnce(any())).thenReturn(Optional.of(false));

        List<Outcome> outcomes = facadeAt(LocalDateTime.of(2026, 6, 10, 12, 0)).registerDue();

        assertThat(outcomes).extracting(Outcome::period).containsExactly(
            new SalesReportPeriod(DAILY, LocalDate.of(2026, 6, 9), LocalDate.of(2026, 6, 9)),
            new SalesReportPeriod(WEEKLY, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 7)),
            new SalesReportPeriod(MONTHLY, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31))
        );
        assertThat(outcomes).extracting(Outcome::registration).containsOnly(Registration.ALREADY_REGISTERED);
    }

    @Test
    @DisplayName("한 단위가 예외 · 락 경합이어도 나머지 단위를 등록한다")
    void oneUnitFailureDoesNotBlockTheOthers() {
        SalesReportSchedulerFacade schedulerFacade = facadeAt(LocalDateTime.of(2026, 6, 1, 9, 0));
        SalesReportException failure = new SalesReportException(SalesReportErrorCode.DISABLED);
        doThrow(failure).when(trigger).scheduledRequest(any(), eq(DAILY));
        when(jobPlanner.registerOnce(argThat(request -> request != null && request.dedupKey().contains(":WEEKLY:")))).thenReturn(Optional.empty());
        when(jobPlanner.registerOnce(argThat(request -> request != null && request.dedupKey().contains(":MONTHLY:")))).thenReturn(Optional.of(true));

        List<Outcome> outcomes = schedulerFacade.registerDue();

        assertThat(outcomes).hasSize(3);
        assertThat(outcomes.get(0).failure()).isSameAs(failure);
        assertThat(outcomes.get(0).registration()).isNull();
        assertThat(outcomes.get(1).registration()).isEqualTo(Registration.BUSY);
        assertThat(outcomes.get(2).registration()).isEqualTo(Registration.REGISTERED);
        verify(trigger).scheduledRequest(any(), eq(WEEKLY));
        verify(trigger).scheduledRequest(any(), eq(MONTHLY));
    }

    @Test
    @DisplayName("등록 중 예외(DB 등)도 그 단위의 실패로만 남는다")
    void registrationFailureIsRecordedPerUnit() {
        IllegalStateException failure = new IllegalStateException("db");
        when(jobPlanner.registerOnce(any())).thenThrow(failure).thenReturn(Optional.of(true));

        List<Outcome> outcomes = facadeAt(LocalDateTime.of(2026, 6, 1, 9, 0)).registerDue();

        assertThat(outcomes).extracting(Outcome::failure).containsExactly(failure, null, null);
        assertThat(outcomes).extracting(Outcome::registration).containsExactly(null, Registration.REGISTERED, Registration.REGISTERED);
    }

    private SalesReportSchedulerFacade facadeAt(LocalDateTime seoulTime) {
        Clock clock = Clock.fixed(seoulTime.atZone(SEOUL).toInstant(), ZoneId.of("UTC"));
        trigger = spy(new SalesReportTriggerProcessor(SALES_REPORT, clock, JsonMapper.builder().build()));
        return new SalesReportSchedulerFacade(trigger, jobPlanner, SALES_REPORT, SCHEDULE, clock);
    }
}
