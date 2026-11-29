package com.commercefoundry.domainlayer.notification.application.info;

import java.time.Instant;

/** 결제 반영 재고 복원 작업 관측 (#808) — 건수와 시각만. */
public record PaymentRestorationObservationInfo(
    Instant observedAt, long pendingCount, Instant oldestPendingCreatedAt, long heldCount, Instant oldestHeldCreatedAt
) {
}
