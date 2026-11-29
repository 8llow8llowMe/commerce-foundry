package com.commercefoundry.domainlayer.order.application.port.out.query;

import java.time.Instant;

/** 환불 기록 연속 실패 관측 (#727) — 같은 스냅숏의 멈춘 클레임 수와 가장 이른 첫 실패 시각. 수가 0 이면 시각은 null 이다. */
public record ClaimRefundRecordingObservationQueryResult(long stuckCount, Instant oldestFirstFailedAt) {
}
