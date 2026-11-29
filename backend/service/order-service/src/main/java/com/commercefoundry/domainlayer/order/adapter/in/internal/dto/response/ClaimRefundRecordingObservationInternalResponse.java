package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** 환불 기록 연속 실패 관측 (#727). 호출자는 operations-service 하나다. 건수와 시각만 싣고 클레임 · 주문 아이디는 싣지 않는다. */
@Schema(description = "환불 기록 연속 실패 현황")
public record ClaimRefundRecordingObservationInternalResponse(

    @Schema(description = "건수를 센 기준 시각 (UTC). 이 시각까지 실패가 시작된 클레임만 센다")
    Instant observedAt,

    @Schema(description = "연속 실패 기준 횟수 — 이 횟수 이상 잇달아 실패한 클레임만 센다")
    int threshold,

    @Schema(description = "환불 기록이 기준 횟수 이상 잇달아 실패해 아직 재시도 중인 클레임 수")
    long stuckCount,

    @Schema(description = "그 클레임들 가운데 가장 이른 연속 실패 시작 시각 (UTC), 없으면 null", nullable = true)
    Instant oldestFirstFailedAt
) {
}
