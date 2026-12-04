package com.commercefoundry.domainlayer.contributionmargin.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 주문·상품·통화별 계산 결과. 통화는 각 행 또는 집계 키로 지정된다. */
public record ContributionMarginResult(List<OrderTotal> orders, Map<ProductKey, Totals> products, Map<CurrencyCode, Totals> currencies) {

    public ContributionMarginResult {
        orders = List.copyOf(orders);
        products = Map.copyOf(products);
        currencies = Map.copyOf(currencies);
    }

    public record OrderTotal(long orderId, CurrencyCode currency, Totals totals) {
    }

    public record ProductKey(long productId, CurrencyCode currency) {
    }

    public enum Status {
        COMPLETE, ESTIMATED, INCOMPLETE
    }

    public enum Reason {
        SKU_MISSING,
        GOODS_COST_MISSING,
        PACKAGING_COST_MISSING,
        GOODS_CURRENCY_MISMATCH,
        PACKAGING_CURRENCY_MISMATCH,
        FEE_UNAVAILABLE,
        FEE_CURRENCY_MISMATCH,
        FEE_NOT_ALLOCATED,
        FEE_PROVISIONAL
    }

    /** pgFee는 미배분 수수료를 포함한다. 순배송비와 반품 차감 수입은 공헌이익에 포함하지 않는다. */
    public record Totals(
        long merchandiseNetSales, long goodsCost, long packagingCost, long pgFee, long unallocatedFee,
        long netShippingRevenue, long returnDeductionRevenue, Set<Reason> reasons
    ) {

        public Totals {
            reasons = Set.copyOf(reasons);
        }

        public Status status() {
            if (reasons.stream().anyMatch(reason -> reason != Reason.FEE_PROVISIONAL)) {
                return Status.INCOMPLETE;
            }
            return reasons.isEmpty() ? Status.COMPLETE : Status.ESTIMATED;
        }

        public long contributionMargin() {
            return BigInteger.valueOf(merchandiseNetSales).subtract(BigInteger.valueOf(goodsCost))
                .subtract(BigInteger.valueOf(packagingCost)).subtract(BigInteger.valueOf(pgFee)).longValueExact();
        }
    }
}
