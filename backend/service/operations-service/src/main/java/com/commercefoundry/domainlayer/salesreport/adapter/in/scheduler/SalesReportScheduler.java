package com.commercefoundry.domainlayer.salesreport.adapter.in.scheduler;

import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSchedule;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase.Outcome;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.properties.SalesReportScheduleProperties;
import com.commercefoundry.global.support.WarnThrottle;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 정기 매출 리포트 등록 트리거 (#220, {@code sales-report.md} §7-6). {@code operations.sales-report.schedule.enabled=true} 일 때만 만든다.
 * 실패는 warn 을 남기고 다음 주기에 다시 시도한다. 락 경합(BUSY)도 다음 주기에 다시 본다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "operations.sales-report.schedule.enabled", havingValue = "true")
public class SalesReportScheduler {

    private final SalesReportSchedulerUseCase salesReportSchedulerUseCase;
    private final WarnThrottle warnings;

    public SalesReportScheduler(
        SalesReportSchedulerUseCase salesReportSchedulerUseCase, SalesReportProperties salesReportProperties,
        SalesReportScheduleProperties scheduleProperties, JobProperties jobProperties
    ) {
        if (!salesReportProperties.enabled()) {
            throw new IllegalStateException(
                "operations.sales-report.schedule.enabled 를 켜려면 operations.sales-report.enabled 를 먼저 켠다 — 꺼져 있으면 등록마다 실패한다."
            );
        }
        // 플래너 항목은 날짜 없는 payload · 슬롯 키(planner:...)로, 이 경로는 날짜 고정 키로 등록해 같은 기간 리포트가 두 번 생긴다
        boolean plannerAlsoSchedules = jobProperties.planner().schedules().stream()
            .anyMatch(schedule -> SalesReportSchedule.JOB_TYPE.equals(schedule.type()));
        if (plannerAlsoSchedules) {
            throw new IllegalStateException(
                "operations.jobs.planner.schedules 에 " + SalesReportSchedule.JOB_TYPE
                    + " 항목이 있다 — operations.sales-report.schedule 과 함께 쓰면 같은 기간 리포트가 두 번 생긴다. 둘 중 하나만 둔다."
            );
        }
        this.salesReportSchedulerUseCase = salesReportSchedulerUseCase;
        this.warnings = new WarnThrottle(scheduleProperties.fixedDelay());
    }

    @Scheduled(
        initialDelayString = "${operations.sales-report.schedule.initial-delay:1m}",
        fixedDelayString = "${operations.sales-report.schedule.fixed-delay:1m}"
    )
    public void registerDue() {
        List<Outcome> outcomes;
        try {
            outcomes = salesReportSchedulerUseCase.registerDue();
        } catch (RuntimeException exception) {
            warn("all", exception);
            return;
        }
        for (Outcome outcome : outcomes) {
            if (outcome.failure() != null) {
                warn(outcome.period().type().name(), outcome.failure());
            } else if (outcome.registration() == Registration.REGISTERED) {
                log.info("scheduled sales report registered. periodType={}, startDate={}, endDate={}",
                    outcome.period().type(), outcome.period().startDate(), outcome.period().endDate());
            }
        }
    }

    private void warn(String periodType, RuntimeException exception) {
        long suppressed = warnings.tryAcquire(periodType + ":" + exception.getClass().getName());
        if (suppressed >= 0) {
            log.warn("scheduled sales report registration failed, will retry. periodType={}, error={}, suppressedSinceLastWarn={}",
                periodType, exception.getClass().getSimpleName(), suppressed, exception);
        }
    }
}
