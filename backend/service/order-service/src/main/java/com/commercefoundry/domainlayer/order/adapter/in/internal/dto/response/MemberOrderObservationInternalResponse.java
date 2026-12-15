package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2). 호출자는 auth-service 하나다. 저장된 상태별 건수와 관측 시각만 싣는다 — 탈퇴 허가 · 거절 판정, 주문 · 클레임 아이디,
 * 금액, 고객 정보, 실패 코드 원문은 싣지 않는다. 결제 원장(payment-service)의 환불 상태는 이 응답에 없다.
 */
@Schema(description = "회원의 주문 · 클레임 상태별 건수")
public record MemberOrderObservationInternalResponse(

    @Schema(description = "관측 기준 시각 (UTC, 마이크로초). 주문 · 클레임 집계는 이 시각 이후의 한 DB 읽기 스냅숏이다")
    Instant observedAt,

    @Schema(description = "주문 상태별 주문 수. 모든 주문 상태를 정해진 순서로 0 건까지 싣는다 — 빠진 상태는 없다")
    List<OrderStatusCount> orderStatusCounts,

    @Schema(description = "클레임 유형 · 상태 · 환불 실패 분류별 클레임 수. 0 건 조합은 싣지 않으며 클레임이 없으면 빈 배열이다")
    List<ClaimStatusCount> claimStatusCounts
) {

    @Schema(description = "주문 상태별 주문 수")
    public record OrderStatusCount(

        @Schema(description = "저장된 주문 상태 코드", example = "DELIVERED")
        String status,

        @Schema(description = "이 상태인 주문 수 (0 이상)")
        long count
    ) {
    }

    @Schema(description = "클레임 유형 · 상태별 클레임 수. 같은 주문의 여러 클레임은 각각 센다")
    public record ClaimStatusCount(

        @Schema(description = "클레임 유형 코드 (CANCELLATION / RETURN)", example = "CANCELLATION")
        String type,

        @Schema(description = "저장된 클레임 상태 코드", example = "REFUND_FAILED")
        String status,

        @Schema(description = "환불 실패 분류 (UNCONFIRMED 결과 미확인 / WAITING 다른 환불에 막힘 / OTHER 그 밖). 상태가 REFUND_FAILED 일 때만 값이 있다",
            example = "UNCONFIRMED", nullable = true)
        String refundFailure,

        @Schema(description = "클레임 수 (1 이상)")
        long count
    ) {
    }
}
