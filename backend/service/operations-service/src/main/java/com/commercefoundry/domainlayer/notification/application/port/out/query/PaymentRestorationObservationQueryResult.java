package com.commercefoundry.domainlayer.notification.application.port.out.query;

import java.time.Instant;

/** order 의 결제 반영 재고 복원 작업 관측 (#808). 수가 0 이면 시각은 null, 시각은 관측 시각 이하여야 한다. */
public record PaymentRestorationObservationQueryResult(
    Instant observedAt, long pendingCount, Instant oldestPendingCreatedAt, long heldCount, Instant oldestHeldCreatedAt
) {
    public PaymentRestorationObservationQueryResult {
        if (observedAt == null || !consistent(observedAt, pendingCount, oldestPendingCreatedAt) || !consistent(observedAt, heldCount, oldestHeldCreatedAt)) {
            throw new IllegalArgumentException("Invalid payment restoration observation");
        }
    }

    private static boolean consistent(Instant observedAt, long count, Instant oldest) {
        return count >= 0 && (count == 0) == (oldest == null) && (oldest == null || !oldest.isAfter(observedAt));
    }
}
