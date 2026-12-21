package com.commercefoundry.domainlayer.supportquality.adapter.in.scheduler;

import com.commercefoundry.domainlayer.supportquality.application.port.in.SupportDailyQualityRebuildScheduleUseCase;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.global.support.WarnThrottle;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@ConditionalOnBooleanProperty(name = {"operations.support-quality.schedule.enabled", "operations.jobs.planner.enabled"})
public class SupportDailyQualityRebuildScheduler {

    private final SupportDailyQualityRebuildScheduleUseCase schedule;
    private final WarnThrottle warnings;

    public SupportDailyQualityRebuildScheduler(SupportDailyQualityRebuildScheduleUseCase schedule, JobProperties properties) {
        this.schedule = schedule;
        this.warnings = new WarnThrottle(properties.planner().fixedDelay());
    }

    @Scheduled(
        initialDelayString = "${operations.jobs.planner.initial-delay}",
        fixedDelayString = "${operations.jobs.planner.fixed-delay}"
    )
    public void registerDue() {
        try {
            if (schedule.registerDue()) {
                log.info("scheduled support daily quality rebuild registered");
            }
        } catch (RuntimeException exception) {
            String errorType = exception.getClass().getSimpleName();
            long suppressed = warnings.tryAcquire(errorType);
            if (suppressed >= 0) {
                log.warn("scheduled support daily quality rebuild registration failed. error={}, suppressedSinceLastWarn={}", errorType, suppressed);
            }
        }
    }
}
