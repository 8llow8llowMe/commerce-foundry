package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;

/**
 * 환불 기록 연속 실패 관측 (#727) — 관측 시각까지 기준 횟수 이상 잇달아 503 {@code ORDER_036} 으로 실패해 아직 재시도 중인 클레임 수와 가장 이른 첫 실패 시각.
 * 수가 0 이면 시각은 null 이고, 시각이 있으면 관측 시각 이하다. 클레임 · 주문 아이디는 담지 않는다.
 */
public record ClaimRefundRecordingObservationInfo(Instant observedAt, int threshold, long stuckCount, Instant oldestFirstFailedAt) {
}
