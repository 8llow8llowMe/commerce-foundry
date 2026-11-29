package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import com.commercefoundry.common.dto.item.MoneyItem;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * 리포트용 주문 매출 집계 (#220). 호출자는 operations-service 하나다. 주문 · 회원 식별자와 고객 정보는 싣지 않는다 — 집계 수치와 상품 아이디 · 주문 시점 상품명만 있다.
 * 금액은 최소 화폐 단위 정수이고 통화는 금액 객체 안에 한 번만 둔다(환산 없음).
 */
@Schema(description = "결제 승인 시각 기준 주문 매출 집계")
public record OrderSalesSummaryInternalResponse(
    @Schema(description = "집계 시작 시각 (UTC, 포함)")
    Instant from,

    @Schema(description = "집계 종료 시각 (UTC, 제외)")
    Instant to,

    @Schema(description = "집계 정의 버전 — 코호트 · 금액 정의가 바뀌면 올라간다", example = "v1")
    String definitionVersion,

    @Schema(description = "통화 · 배송 범위 코드 오름차순. 대상 주문이 없으면 빈 배열")
    List<Group> groups,

    @Schema(description = "상품 · 통화별 주문 항목 합. 줄 금액 합 내림차순 · 상품 아이디 오름차순, 최대 1000행")
    List<Product> products,

    @Schema(description = "상품 행이 1000행 상한에서 잘렸으면 true")
    boolean productsTruncated
) {

    @Schema(description = "통화 · 배송 범위별 매출. 통화는 금액 객체 안에 있다")
    public record Group(
        @Schema(description = "배송 범위 코드 (DOMESTIC / INTERNATIONAL)", example = "DOMESTIC")
        String shippingScope,

        @Schema(description = "결제 승인된 주문 수")
        long paidOrderCount,

        @Schema(description = "상품 합계의 합 (주문 시점 스냅숏)")
        MoneyItem itemsAmount,

        @Schema(description = "받은 배송비의 합 (주문 시점 스냅숏)")
        MoneyItem shippingFeeAmount,

        @Schema(description = "결제 금액의 합 = 상품 합계 + 배송비")
        MoneyItem grossAmount,

        @Schema(description = "이 주문들의 클레임 중 환불이 기록된 것(환불 완료 · 재고 복원 실패 · 완료)의 환불액 합")
        MoneyItem refundedAmount,

        @Schema(description = "순매출 = 결제 금액 합 − 환불액 합")
        MoneyItem netAmount,

        @Schema(description = "거절되지 않은 취소 클레임이 하나라도 있는 주문 수")
        long cancellationOrderCount,

        @Schema(description = "거절되지 않은 반품 클레임이 하나라도 있는 주문 수")
        long returnOrderCount
    ) {
    }

    @Schema(description = "상품 · 통화별 주문 항목 합. 통화는 lineAmount 안에 있다")
    public record Product(
        @Schema(description = "상품 아이디")
        String productId,

        @Schema(description = "가장 최근 주문 항목의 주문 시점 상품명")
        String productName,

        @Schema(description = "주문 수량 합")
        long quantity,

        @Schema(description = "줄 금액(판매가 × 수량)의 합")
        MoneyItem lineAmount,

        @Schema(description = "이 상품이 담긴 주문 수")
        long orderCount
    ) {
    }
}
