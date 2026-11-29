package com.commercefoundry.domainlayer.salesreport.application.port.out.query;

import java.util.List;

/**
 * order-service 결제 승인 코호트 매출 집계 한 구간 ({@code order-flow-guide.md} §2-6). 금액은 최소 화폐 단위, 통화는 행마다 하나다.
 * 계약 검사(음수 · 빠진 칸 · 중복 키 · 행 안 통화 불일치)는 어댑터가 끝냈다.
 *
 * @param definitionVersion 원천 집계 정의 버전(예: v1)
 * @param productsTruncated 원천이 상품 행을 통화별 1000행 상한에서 잘랐으면 true
 */
public record OrderSalesSummaryQueryResult(String definitionVersion, List<Group> groups, List<Product> products, boolean productsTruncated) {

    public OrderSalesSummaryQueryResult {
        groups = List.copyOf(groups);
        products = List.copyOf(products);
    }

    /** (통화, 배송 범위)별 매출. */
    public record Group(String currency, String shippingScope, long paidOrderCount, long itemsAmount, long shippingFeeAmount, long grossAmount,
                        long refundedAmount, long netAmount, long cancellationOrderCount, long returnOrderCount) {
    }

    /** (상품, 통화)별 주문 항목 합. 상품명은 그 묶음의 가장 최근 주문 시점 이름이다. */
    public record Product(long productId, String currency, String productName, long quantity, long lineAmount, long orderCount) {
    }
}
