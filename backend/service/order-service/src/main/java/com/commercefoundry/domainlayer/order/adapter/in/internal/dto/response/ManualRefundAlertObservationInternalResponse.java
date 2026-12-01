package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;

public record ManualRefundAlertObservationInternalResponse(
    Instant observedAt,
    long scanGeneration,
    Bucket permanentDivergence,
    Bucket restorationFailed,
    Bucket orderCleanupFailed
) {
    public record Bucket(long count, Instant oldestAt) {
    }
}
