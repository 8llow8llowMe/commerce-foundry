package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Instant;
import java.util.List;

/**
 * 리포트용 주문 매출 집계 (#220, 정의 {@code definitionVersion}) — 결제 승인 시각 {@code [from, to)} 코호트의 (통화, 배송 범위)별 매출과 (상품, 통화)별 항목 합.
 * 통화는 금액 안에 있고 환산하지 않는다. 주문 · 회원 식별자는 담지 않는다. {@code productsTruncated} 면 상품 행이 상한에서 잘렸다.
 */
public record OrderSalesSummaryInfo(
    Instant from, Instant to, String definitionVersion, List<Group> groups, List<Product> products, boolean productsTruncated
) {

    public OrderSalesSummaryInfo {
        groups = List.copyOf(groups);
        products = List.copyOf(products);
    }

    /** (통화, 배송 범위) 한 묶음 — 금액은 모두 같은 통화다. {@code netAmount = grossAmount − refundedAmount}. */
    public record Group(
        ShippingScope shippingScope, long paidOrderCount, Money itemsAmount, Money shippingFeeAmount, Money grossAmount, Money refundedAmount,
        Money netAmount, long cancellationOrderCount, long returnOrderCount
    ) {
    }

    /** (상품, 통화) 한 묶음 — 코호트 주문 항목의 수량 · 줄 금액 합과 주문 수. 상품명은 가장 최근 주문 항목의 주문 시점 이름이다. */
    public record Product(long productId, String productName, long quantity, Money lineAmount, long orderCount) {
    }
}
