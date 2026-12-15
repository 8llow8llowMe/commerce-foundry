package com.commercefoundry.domainlayer.salesreport.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase.Outcome;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.properties.SalesReportScheduleProperties;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SalesReportSchedulerTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final SalesReportScheduleProperties SCHEDULE = new SalesReportScheduleProperties(
        true, Duration.ofMinutes(1), Duration.ofMinutes(1), LocalTime.of(7, 0), LocalTime.of(7, 30), LocalTime.of(8, 0)
    );
    private static final SalesReportPeriod DAILY = new SalesReportPeriod(SalesReportPeriod.Type.DAILY, LocalDate.of(2026, 5, 31), LocalDate.of(2026, 5, 31));

    private final SalesReportSchedulerUseCase useCase = mock(SalesReportSchedulerUseCase.class);

    @Test
    @DisplayName("operations.sales-report.enabled 가 꺼져 있으면 기동하지 않는다")
    void requiresTheSalesReportFlag() {
        assertThatThrownBy(() -> new SalesReportScheduler(useCase, salesReport(false), SCHEDULE, JobFixtures.properties()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("operations.sales-report.enabled");
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("플래너 스케줄에 SALES_REPORT 항목이 있으면 기동하지 않는다 — 같은 기간 리포트가 두 번 생긴다")
    void rejectsThePlannerSalesReportSchedule() {
        assertThatThrownBy(() -> new SalesReportScheduler(useCase, salesReport(true), SCHEDULE, jobsWithPlannerSchedule("SALES_REPORT")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("SALES_REPORT");
    }

    @Test
    @DisplayName("다른 종류의 플래너 스케줄은 함께 둘 수 있다")
    void allowsOtherPlannerSchedules() {
        assertThatCode(() -> new SalesReportScheduler(useCase, salesReport(true), SCHEDULE, jobsWithPlannerSchedule("SALES_DAILY_AGGREGATE")))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("유스케이스 예외 · 단위 실패는 삼키고 다음 주기에 다시 부른다")
    void swallowsFailuresAndKeepsTheScheduleAlive() {
        SalesReportScheduler scheduler = new SalesReportScheduler(useCase, salesReport(true), SCHEDULE, JobFixtures.properties());
        when(useCase.registerDue())
            .thenThrow(new IllegalStateException("db"))
            .thenReturn(List.of(Outcome.failed(DAILY, new IllegalStateException("db"))))
            .thenReturn(List.of(Outcome.of(DAILY, Registration.REGISTERED)));

        assertThatCode(scheduler::registerDue).doesNotThrowAnyException();
        assertThatCode(scheduler::registerDue).doesNotThrowAnyException();
        assertThatCode(scheduler::registerDue).doesNotThrowAnyException();
        verify(useCase, times(3)).registerDue();
    }

    @Test
    @DisplayName("플래그가 없거나 false 면 빈을 만들지 않고, true 면 만든다")
    void beanFollowsTheScheduleFlag() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(SalesReportSchedulerUseCase.class, () -> useCase)
            .withBean(SalesReportProperties.class, () -> salesReport(true))
            .withBean(SalesReportScheduleProperties.class, () -> SCHEDULE)
            .withBean(JobProperties.class, JobFixtures::properties)
            .withUserConfiguration(SalesReportScheduler.class);

        runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SalesReportScheduler.class));
        runner.withPropertyValues("operations.sales-report.schedule.enabled=false")
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SalesReportScheduler.class));
        runner.withPropertyValues("operations.sales-report.schedule.enabled=true")
            .run(context -> assertThat(context).hasNotFailed().hasSingleBean(SalesReportScheduler.class));
        verifyNoInteractions(useCase);
    }

    private static SalesReportProperties salesReport(boolean enabled) {
        return new SalesReportProperties(enabled, SEOUL, null, false);
    }

    private static JobProperties jobsWithPlannerSchedule(String type) {
        JobProperties base = JobFixtures.properties();
        JobProperties.Planner planner = base.planner();
        JobProperties.Planner.Schedule schedule = new JobProperties.Planner.Schedule(
            type, JobProperties.Planner.Cadence.DAILY, LocalTime.of(7, 0), SEOUL, null, null, null, 0
        );
        return new JobProperties(base.worker(), base.leaseSweep(), base.retry(), base.result(), new JobProperties.Planner(
            planner.enabled(), planner.initialDelay(), planner.fixedDelay(), planner.lockAtMost(), planner.catchUp(), List.of(schedule)
        ));
    }
}
