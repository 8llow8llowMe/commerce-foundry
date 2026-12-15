package com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler;

import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsRetentionSchedulerUseCase;
import java.time.Clock;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class VisitAnalyticsRetentionScheduler {

    private final VisitAnalyticsRetentionSchedulerUseCase useCase;
    private final LockProvider locks;
    private final Clock clock;

    // 운영 DDL 적용 전에는 국가 집계 테이블이 없을 수 있어 승인 뒤에만 켠다 (docs/visit-analytics.md)
    @Value("${visit-analytics.country-retention.enabled:${VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED:false}}")
    private boolean countryRetentionEnabled;

    @Scheduled(cron = "0 10 3 * * *", zone = "Asia/Seoul")
    public void purgeExpiredData() {
        var lock = locks.lock(new LockConfiguration(clock.instant(), "operations-visit-analytics-retention",
            Duration.ofMinutes(30), Duration.ofMinutes(1)));
        if (lock.isEmpty()) {
            return;
        }
        try {
            useCase.purgeExpiredData();
            purgeCountryAggregates();
        } finally {
            lock.get().unlock();
        }
    }

    /** 기존 삭제는 이미 커밋된 뒤다 — 국가 삭제 실패는 원인 클래스만 남기고 삼킨다 (메시지·SQL 원문 로그 금지). */
    private void purgeCountryAggregates() {
        if (!countryRetentionEnabled) {
            return;
        }
        try {
            useCase.purgeExpiredCountryAggregates();
        } catch (RuntimeException e) {
            log.warn("방문 분석 국가 집계 보존 삭제 실패 cause={}", e.getClass().getName());
        }
    }
}
