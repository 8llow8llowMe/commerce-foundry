package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/**
 * 어드민 주문 정리 미리보기 (#695 PR-3 · PR-4 반품, {@code order-flow-guide.md} §5 "주문 정리"). 잠그지 않은 판정이라 표시용이고, 실행이 잠근 뒤 같은 판정을 다시 한다.
 * 실행 요청에는 {@code version} · {@code orderStatus.code} · {@code action.code} 를 그대로 보낸다.
 */
@Schema(description = "어드민 클레임 주문 정리 미리보기 — 실행 때 다시 판정하므로 표시용이다")
public record ClaimOrderSettlementPreviewResponse(
    @Schema(description = "클레임 아이디", example = "4611686018427387904")
    String claimId,

    @Schema(description = "주문 아이디", example = "4611686018427387905")
    String orderId,

    @Schema(description = "화면 버전 — 실행 요청의 expectedVersion 으로 그대로 보낸다. 상세의 recovery.version 과 같은 값이다", example = "3")
    long version,

    @Schema(description = "서버가 판정한 정리 방법 — 취소: CANCEL_ORDER(주문 취소 완료) · RESUME_ORDER(결제 완료로 복귀) · "
        + "CLOSE_WITHOUT_RESTOCK(출고된 주문, 재고 복원 없이 종결), 반품: COMPLETE_RETURN(반품 완료) · RESUME_DELIVERED(배송 완료로 복귀), 공통: KEEP_ORDER(주문 상태 유지). "
        + "실행 요청의 expectedAction 으로 code 를 그대로 보낸다. 판정이 정리 방법을 정하지 못했으면 null(blocker 가 FEATURE_OFF 여도, 주문이 없어도 그럴 수 있다)",
        nullable = true)
    CodeNameDescriptionMetadata action,

    @Schema(description = "지금 정리할 수 없는 이유 — FEATURE_OFF(기능 꺼짐, 실행 503 ORDER_077) · NOT_TARGET(정리 대상 아님, 409 ORDER_041) · "
        + "ORDER_NOT_SETTLEABLE · OTHER_CANCELLATION_OPEN(409 ORDER_074) · REFUND_TOTAL_MISMATCH(409 ORDER_075) · AUTO_PROCESSING_OFF(자동 처리 꺼짐, 503 ORDER_040). "
        + "우선순위는 기능 꺼짐 → 데이터 이유 → 자동 처리 꺼짐이다. 정리할 수 있으면 null", nullable = true)
    CodeNameDescriptionMetadata blocker,

    @Schema(description = "지금 정리할 수 있는가 — blocker 가 null 일 때만 true")
    boolean settleable,

    @Schema(description = "지금 주문 상태 — 실행 요청의 expectedOrderStatus 로 code 를 그대로 보낸다. 주문이 없으면(데이터 이상) null", nullable = true)
    CodeNameDescriptionMetadata orderStatus,

    @Schema(description = "정리 뒤 주문 상태. 정리 방법이 없으면 null", nullable = true)
    CodeNameDescriptionMetadata nextOrderStatus,

    @Schema(description = "정리 뒤 이 취소 · 반품의 수량을 재고로 되돌리는가 — 반품은 승인 때 고른 재고 복원 여부를 따른다. "
        + "CLOSE_WITHOUT_RESTOCK · 재고로 되돌리지 않는 반품 · 정리 방법 없음이면 false")
    boolean restoresStock,

    @Schema(description = "돈 대조 — 저장된 결제 기록 · 주문 금액 · 기록된 환불만 본다(결제사를 부르지 않는다). 막혔어도 계산할 수 있는 만큼 싣는다")
    RefundCheckItem refundCheck,

    @Schema(description = "운영자 안내 — RETRIEVE_SHIPPED_GOODS(출고 상품 회수 확인) · REMAINING_QUANTITY_SHIPS(남은 수량 출고) · "
        + "OTHER_UNSETTLED_CANCELLATION(정리할 취소 더 있음) · RETURN_NOT_RESTOCKED(재고 미복원 반품) · OTHER_RETURN_OPEN(다른 반품 진행 중) · "
        + "PURCHASE_CONFIRMED_KEPT(구매 확정 주문 상태 유지) · OTHER_UNSETTLED_RETURN(정리할 반품 더 있음) · MANUAL_RESTOCK_CHECK(수동 재고 조정 확인 — "
        + "재고로 되돌리는 반품). 정리할 취소 · 반품 더 있음은 대상 유형과 무관하게 붙는다. 표시 전용이라 실행 요청에 보내지 않는다. 없으면 빈 배열")
    List<CodeNameDescriptionMetadata> notices
) {
    @Schema(description = "주문 정리 돈 대조 — paid = 주문서 총액이고 settledRefund = expectedSettledRefund 여야 matched 다. 반품이 있으면 settledRefund + "
        + "returnDeduction 이 paid 를 넘지 않아야 하고, 남은 수량을 다 반품했으면 paid 와 같아야 한다(일부 반품은 expectedSettledRefund 가 null)")
    public record RefundCheckItem(
        @Schema(description = "결제 총액. 결제 완료 기록이 없으면 null", nullable = true)
        MoneyItem paid,

        @Schema(description = "환불이 기록된 취소 · 반품(이 클레임 포함)의 환불액 합 — 실제로 나간 돈. 통화가 섞였거나 계산할 수 없으면 null", nullable = true)
        MoneyItem settledRefund,

        @Schema(description = "환불이 기록된 반품의 승인 차감액 합(반품 배송비 등 — 돌려주지 않은 돈). 반품이 없거나 계산할 수 없으면 null", nullable = true)
        MoneyItem returnDeduction,

        @Schema(description = "settledRefund 가 맞아야 할 값 — 반품이 없으면 주문서 총액 − 남은 수량 금액, 남은 수량을 다 반품했으면 주문서 총액 − returnDeduction. "
            + "일부만 반품했거나 수량이 맞지 않으면 null", nullable = true)
        MoneyItem expectedSettledRefund,

        @Schema(description = "결제 기록 · 통화 · 금액이 모두 맞는가. blocker 가 REFUND_TOTAL_MISMATCH 면 false 지만 반대는 성립하지 않는다 — 다른 이유로 먼저 "
            + "막혔거나 계산할 수 없어도 false 다. 막힌 이유는 blocker 로 판단한다")
        boolean matched
    ) {
    }
}
