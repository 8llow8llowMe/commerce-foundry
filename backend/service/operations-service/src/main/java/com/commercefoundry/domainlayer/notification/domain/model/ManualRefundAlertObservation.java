package com.commercefoundry.domainlayer.notification.domain.model;

import java.time.Instant;
import java.util.Objects;

/** 이미 확정된 수동 환불 대사의 원천 집계. 세대는 페이지가 커밋될 때 전진한다. */
public record ManualRefundAlertObservation(
    Instant observedAt,
    long scanGeneration,
    Bucket permanentDivergence,
    Bucket restorationFailed,
    Bucket orderCleanupFailed
) {
    public ManualRefundAlertObservation {
        Objects.requireNonNull(observedAt);
        if (scanGeneration <= 0 || observedAt.getNano() % 1000 != 0) {
            throw new IllegalArgumentException("Invalid manual refund observation watermark");
        }
        verifyOldest(permanentDivergence, observedAt);
        verifyOldest(restorationFailed, observedAt);
        verifyOldest(orderCleanupFailed, observedAt);
    }

    public enum Category { PERMANENT_DIVERGENCE, RESTORATION_FAILED, ORDER_CLEANUP_FAILED }

    public record Bucket(long count, Instant oldestAt) {
        public Bucket {
            if (count < 0 || (count == 0) != (oldestAt == null) || oldestAt != null && oldestAt.getNano() % 1000 != 0) {
                throw new IllegalArgumentException("Invalid manual refund observation bucket");
            }
        }
    }

    public Bucket bucket(Category category) {
        return switch (category) {
            case PERMANENT_DIVERGENCE -> permanentDivergence;
            case RESTORATION_FAILED -> restorationFailed;
            case ORDER_CLEANUP_FAILED -> orderCleanupFailed;
        };
    }

    private static void verifyOldest(Bucket bucket, Instant observedAt) {
        Objects.requireNonNull(bucket);
        if (bucket.oldestAt() != null && bucket.oldestAt().isAfter(observedAt)) {
            throw new IllegalArgumentException("Invalid manual refund observation chronology");
        }
    }
}
