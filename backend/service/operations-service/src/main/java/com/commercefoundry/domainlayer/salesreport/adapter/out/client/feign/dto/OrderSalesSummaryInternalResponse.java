package com.commercefoundry.domainlayer.salesreport.adapter.out.client.feign.dto;

import java.time.Instant;
import java.util.List;

/**
 * order-service {@code GET /internal/v1/orders/sales-summary} 의 {@code dataBody} ({@code order-flow-guide.md} §2-6).
 * 칸은 모두 래퍼 타입이다 — 빠진 칸을 0 · false 로 받지 않고 support 가 계약 위반으로 거절한다.
 */
public record OrderSalesSummaryInternalResponse(
    Instant from,

    Instant to,

    String definitionVersion,

    List<Group> groups,

    List<Product> products,

    Boolean productsTruncated
) {

    public record Group(
        String shippingScope,

        Long paidOrderCount,

        Money itemsAmount,

        Money shippingFeeAmount,

        Money grossAmount,

        Money refundedAmount,

        Money netAmount,

        Long cancellationOrderCount,

        Long returnOrderCount
    ) {
    }

    public record Product(
        String productId,

        String productName,

        Long quantity,

        Money lineAmount,

        Long orderCount
    ) {
    }

    /** 최소 화폐 단위 정수 + 통화 코드. */
    public record Money(
        Long amount,

        String currency
    ) {
    }
}
