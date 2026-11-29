package com.commercefoundry.domainlayer.notification.application.info;

import java.time.Instant;

/** 환불 기록 연속 실패 관측 (#727) — 기준 · 건수 · 시각만. */
public record RefundRecordingObservationInfo(Instant observedAt, int threshold, long stuckCount, Instant oldestFirstFailedAt) {
}
