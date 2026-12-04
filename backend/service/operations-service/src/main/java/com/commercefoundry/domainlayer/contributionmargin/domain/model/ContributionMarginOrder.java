package com.commercefoundry.domainlayer.contributionmargin.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.List;
import java.util.Objects;

/** 결제 승인과 확정 클레임을 반영한 계산용 주문 스냅숏. 금액은 통화별 최소 단위다. */
public record ContributionMarginOrder(
    long orderId, long paymentId, CurrencyCode currency, List<Line> lines, Fee fee, Money netShippingRevenue, Money returnDeductionRevenue
) {

    public ContributionMarginOrder {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(fee, "fee");
        lines = List.copyOf(lines);
        if (orderId <= 0 || paymentId <= 0 || lines.isEmpty()) {
            throw new IllegalArgumentException("승인된 주문, 결제, 주문 라인이 필요합니다");
        }
        if (netShippingRevenue.currency() != currency || returnDeductionRevenue.currency() != currency
            || lines.stream().anyMatch(line -> line.unitPrice().currency() != currency)) {
            throw new IllegalArgumentException("매출 입력은 주문 통화와 같아야 합니다");
        }
    }

    /** nullable SKU·원가는 미확보를 뜻한다. 재입고 반품 수량은 실제 복원이 끝난 반품만 포함한다. */
    public record Line(
        long lineId, long productId, Long skuId, Money unitPrice, long quantity, long canceled, long returned, long restocked,
        Money goodsUnitCost, Money packagingUnitCost
    ) {

        public Line {
            Objects.requireNonNull(unitPrice, "unitPrice");
            if (lineId <= 0 || productId <= 0 || (skuId != null && skuId <= 0)) {
                throw new IllegalArgumentException("주문 라인 식별자가 올바르지 않습니다");
            }
            if (quantity <= 0 || canceled < 0 || canceled > quantity || returned < 0 || returned > quantity - canceled
                || restocked < 0 || restocked > returned) {
                throw new IllegalArgumentException("주문 라인의 확정 취소·반품·재입고 수량이 올바르지 않습니다");
            }
            if (skuId == null && (goodsUnitCost != null || packagingUnitCost != null)) {
                throw new IllegalArgumentException("SKU를 확인하지 못한 라인에 원가를 연결할 수 없습니다");
            }
        }
    }

    public enum FeeStatus {
        CONFIRMED, PROVISIONAL, UNAVAILABLE
    }

    /** 순수수료는 음수일 수 있다. UNAVAILABLE이면 금액·통화가 모두 없다. */
    public record Fee(FeeStatus status, Long amount, CurrencyCode currency) {

        public Fee {
            Objects.requireNonNull(status, "status");
            if (status == FeeStatus.UNAVAILABLE ? amount != null || currency != null : amount == null || currency == null) {
                throw new IllegalArgumentException("수수료 상태와 금액·통화가 일치하지 않습니다");
            }
        }
    }
}
