package com.commercefoundry.domainlayer.notification.application.port.out.query;

import java.time.Instant;

/** order 의 환불 기록 연속 실패 관측 (#727). 기준은 2 이상, 수가 0 이면 시각은 null, 시각은 관측 시각 이하여야 한다. */
public record RefundRecordingObservationQueryResult(Instant observedAt, int threshold, long stuckCount, Instant oldestFirstFailedAt) {

    public RefundRecordingObservationQueryResult {
        if (observedAt == null || threshold < 2 || stuckCount < 0 || (stuckCount == 0) != (oldestFirstFailedAt == null)
            || (oldestFirstFailedAt != null && oldestFirstFailedAt.isAfter(observedAt))) {
            throw new IllegalArgumentException("Invalid refund recording observation");
        }
    }
}
