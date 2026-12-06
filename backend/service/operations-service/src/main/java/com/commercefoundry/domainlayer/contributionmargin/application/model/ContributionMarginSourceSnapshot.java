package com.commercefoundry.domainlayer.contributionmargin.application.model;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 조회한 원천과 계산 가능 여부를 함께 보존하는 작업 내부의 불변 결과. 저장 모델은 후속이다. */
public record ContributionMarginSourceSnapshot(
    OrderSource order, Map<CostKey, Costs> costs, PaymentFee paymentFee, Set<Gap> gaps, Optional<ContributionMarginOrder> calculationInput
) {

    public ContributionMarginSourceSnapshot {
        costs = Map.copyOf(costs);
        gaps = Set.copyOf(gaps);
    }

    public enum Gap {
        ORDER_LINES_MISSING, REFUND_FACTS_MISSING, RETURN_RESTOCK_UNKNOWN,
        SKU_MISSING, SKU_COST_SNAPSHOT_MISSING, GOODS_COST_MISSING, PACKAGING_COST_MISSING, GOODS_CURRENCY_MISMATCH, PACKAGING_CURRENCY_MISMATCH,
        FEE_UNAVAILABLE, FEE_PROVISIONAL, FEE_CURRENCY_MISMATCH
    }

    /**
     * 호출자가 확인한 승인 주문. 빈 lines는 라인 원천 미확보, null refundFacts는 환불·배송 자료의 완결성 미확보다.
     */
    public record OrderSource(long orderId, long paymentId, Instant approvedAt, CurrencyCode currency, List<SaleLine> lines, RefundFacts refundFacts) {

        public OrderSource {
            if (orderId <= 0 || paymentId <= 0) {
                throw new IllegalArgumentException("승인 주문·결제 식별자가 올바르지 않습니다");
            }
            Objects.requireNonNull(approvedAt, "approvedAt");
            Objects.requireNonNull(currency, "currency");
            lines = List.copyOf(lines);
        }
    }

    public record SaleLine(long lineId, long productId, Long skuId, Money unitPrice, long quantity) {

        public SaleLine {
            if (lineId <= 0 || productId <= 0 || quantity <= 0 || (skuId != null && skuId <= 0)) {
                throw new IllegalArgumentException("주문 라인 식별자 또는 수량이 올바르지 않습니다");
            }
            Objects.requireNonNull(unitPrice, "unitPrice");
        }
    }

    /** 확정된 목록이 비어 있으면 환불이 없음을 뜻한다. 두 수입은 주문 소유 원천이 제공한다. */
    public record RefundFacts(List<RefundLine> lines, Money netShippingRevenue, Money returnDeductionRevenue) {

        public RefundFacts {
            lines = List.copyOf(lines);
            Objects.requireNonNull(netShippingRevenue, "netShippingRevenue");
            Objects.requireNonNull(returnDeductionRevenue, "returnDeductionRevenue");
        }
    }

    public enum RefundKind {
        CANCELLATION, RETURN
    }

    /** 취소에는 재입고 수량이 해당 없다. 반품의 null은 실제 재입고 여부 미확보다. */
    public record RefundLine(long claimId, long lineId, RefundKind kind, CurrencyCode currency, long quantity, Long restockedQuantity) {

        public RefundLine {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(currency, "currency");
            if (claimId <= 0 || lineId <= 0 || quantity <= 0) {
                throw new IllegalArgumentException("확정 환불 식별자 또는 수량이 올바르지 않습니다");
            }
            if (restockedQuantity != null && (kind != RefundKind.RETURN || restockedQuantity < 0 || restockedQuantity > quantity)) {
                throw new IllegalArgumentException("반품의 실제 재입고 수량이 올바르지 않습니다");
            }
        }
    }
}
