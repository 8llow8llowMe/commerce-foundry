package com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler;

import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitAnalyticsRetentionSchedulerUseCase;
import java.time.Clock;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class VisitAnalyticsRetentionScheduler {

    private final VisitAnalyticsRetentionSchedulerUseCase useCase;
    private final LockProvider locks;
    private final Clock clock;
    // 운영 DDL 적용 전에는 국가 집계 테이블이 없을 수 있어 승인 뒤에만 켠다 (docs/visit-analytics.md)
    private final boolean countryRetentionEnabled;

    public VisitAnalyticsRetentionScheduler(VisitAnalyticsRetentionSchedulerUseCase useCase, LockProvider locks, Clock clock,
        @Value("${visit-analytics.country-retention.enabled:${VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED:false}}") boolean countryRetentionEnabled,
        @Value("${visit-analytics.country-collection.enabled:${VISIT_ANALYTICS_COUNTRY_COLLECTION_ENABLED:false}}") boolean countryCollectionEnabled) {
        // 보존 삭제 없이 쌓이면 국가 행이 400일을 넘어 남는다 — visit-analytics.enabled 와 무관하게 이 조합으로는 기동하지 않는다
        if (countryCollectionEnabled && !countryRetentionEnabled) {
            throw new IllegalStateException("visit-analytics.country-collection.enabled 를 켜려면 "
                + "visit-analytics.country-retention.enabled(VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED) 를 먼저 켠다.");
        }
        this.useCase = useCase;
        this.locks = locks;
        this.clock = clock;
        this.countryRetentionEnabled = countryRetentionEnabled;
    }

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
