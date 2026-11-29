package com.commercefoundry.domainlayer.order.adapter.in.web.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "일부 취소 접수 결과. 새 접수 201, 같은 Idempotency-Key · 같은 본문 재요청 200(같은 접수를 지금 상태로)")
public record OrderPartialCancellationResponse(

    @Schema(description = "취소 접수(클레임) 아이디 — 주문 클레임 목록(GET .../claims)의 claimId 와 같다", example = "4611686018427387906")
    String claimId,

    @Schema(description = "주문 아이디", example = "4611686018427387904")
    String orderId,

    @Schema(description = "응답 시점의 주문 상태 — 환불이 끝났으면 PAID(남은 상품은 그대로 준비 · 출고) 또는 마지막 수량까지 취소해 CANCELED, 환불 처리 중이면 "
        + "CANCEL_REQUESTED(취소 처리 중 — 그동안 주문 전체의 출고가 잠시 멈춘다)",
        example = "{\"code\":\"PAID\",\"name\":\"결제 완료\",\"description\":\"결제가 완료되었습니다.\"}")
    CodeNameDescriptionMetadata orderStatus,

    @Schema(description = "취소 접수 상태 — REQUESTED · REFUND_FAILED · RESTORATION_FAILED 는 처리 중, REFUNDED · COMPLETED 는 환불 완료")
    CodeNameDescriptionMetadata status,

    @Schema(description = "취소한 항목 (주문 항목 아이디 오름차순)")
    List<Item> items,

    @Schema(description = "환불 내역 — 접수 때 계산한 값이다(나중에 다른 취소가 끝나도 바뀌지 않는다)")
    Refund refund,

    @Schema(description = "접수 시각 (UTC). 같은 키 재요청에서도 같다")
    Instant requestedAt
) {

    @Schema(name = "OrderPartialCancellationResponseItem", description = "취소한 항목")
    public record Item(

        @Schema(description = "주문 항목 아이디", example = "4611686018427387905")
        String orderItemId,

        @Schema(description = "취소한 수량", example = "1")
        int quantity,

        @Schema(description = "취소 사유 코드 · 이름 · 설명")
        CodeNameDescriptionMetadata reason
    ) {
    }

    /**
     * 일부 취소 환불 내역 (#684) — 접수 응답과 미리보기 응답이 같은 모양을 쓴다. 금액은 모두 주문 통화의 최소 단위이고 {@code refundAmount = itemsAmount +
     * shippingFeeRefund − shippingFeeRecharge} 다.
     */
    @Schema(name = "OrderPartialCancellationRefund", description = "일부 취소 환불 내역 — refundAmount = itemsAmount + shippingFeeRefund − shippingFeeRecharge")
    public record Refund(

        @Schema(description = "취소한 상품 금액 (단가 × 취소 수량의 합)")
        MoneyItem itemsAmount,

        @Schema(description = "돌려받는 배송비 — 마지막 남은 상품까지 취소해 배송비가 줄었을 때. 없으면 0")
        MoneyItem shippingFeeRefund,

        @Schema(description = "다시 내는 배송비 — 남은 상품 금액이 무료배송 기준 아래로 내려가 배송비가 생겼을 때 환불에서 뺀다. 없으면 0")
        MoneyItem shippingFeeRecharge,

        @Schema(description = "돌려받을 금액 (0보다 크다). 미리보기의 이 값을 접수 본문 expectedRefundAmount 로 그대로 보낸다")
        MoneyItem refundAmount
    ) {
    }
}
