package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;

public record ManualRefundAlertObservationInfo(
    Instant observedAt,
    long scanGeneration,
    Bucket permanentDivergence,
    Bucket restorationFailed,
    Bucket orderCleanupFailed
) {
    public record Bucket(long count, Instant oldestAt) {
    }
}
