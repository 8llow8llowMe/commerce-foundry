package com.commercefoundry.domainlayer.contributionmargin.application.model;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.OrderSource;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundLine;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 승인 주문과 기록된 확정 환불의 주문 소유 원자료 (#1079). 금액은 모두 통화별 최소 단위다. */
public record ContributionMarginOrderFacts(
    long orderId, long paymentId, Instant approvedAt, CurrencyCode currency, Money itemsAmount, Money shippingFee, Money totalAmount,
    List<Line> lines, List<RecordedRefund> refunds
) {

    public ContributionMarginOrderFacts {
        Objects.requireNonNull(currency, "currency");
        lines = List.copyOf(lines);
        refunds = List.copyOf(refunds);
    }

    public OrderSource toOrderSource() {
        Map<Long, SaleLine> saleLines = verifyOrderAmounts();
        Map<Long, Long> remainingQuantities = new HashMap<>();
        saleLines.forEach((lineId, line) -> remainingQuantities.put(lineId, line.quantity()));
        Map<Long, ClaimEvidence> claims = new HashMap<>();
        List<RefundLine> refundLines = new ArrayList<>();
        Money remainingAfterRefunds = totalAmount;
        Money deductions = Money.zero(currency);
        Money netMerchandise = itemsAmount;
        for (RecordedRefund refund : refunds) {
            var evidence = verifyRefund(refund);
            var previous = claims.putIfAbsent(refund.claimId(), evidence);
            if (previous != null) {
                if (!previous.equals(evidence)) {
                    throw new IllegalArgumentException("동일 클레임의 금액, 상태 또는 확정 환불 라인이 다릅니다");
                }
                continue;
            }
            remainingAfterRefunds = remainingAfterRefunds.minus(evidence.recordedRefund()).minus(evidence.deduction());
            deductions = deductions.plus(evidence.deduction());
            for (RefundLine line : evidence.lines().values()) {
                Long remaining = remainingQuantities.get(line.lineId());
                if (remaining == null || line.quantity() > remaining) {
                    throw new IllegalArgumentException("확정 환불의 주문 라인 또는 수량이 올바르지 않습니다");
                }
                remainingQuantities.put(line.lineId(), remaining - line.quantity());
                netMerchandise = netMerchandise.minus(saleLines.get(line.lineId()).unitPrice().times(line.quantity()));
                refundLines.add(line);
            }
        }
        // #220의 승인액 - 기록 환불액을 상품, 배송, 반품 차감으로 분리한다.
        if (netMerchandise.isGreaterThan(remainingAfterRefunds)) {
            throw new IllegalArgumentException("기록된 주문·확정 환불로 비음수 순배송비를 입증할 수 없습니다");
        }
        if (!remainingAfterRefunds.isZero() && remainingQuantities.values().stream().allMatch(quantity -> quantity == 0)) {
            throw new IllegalArgumentException("전량 취소·반품 후 환불과 차감을 반영한 주문 잔액이 남아 있습니다");
        }
        var refundFacts = new RefundFacts(refundLines, remainingAfterRefunds.minus(netMerchandise), deductions);
        return new OrderSource(orderId, paymentId, approvedAt, currency, List.copyOf(saleLines.values()), refundFacts);
    }

    private Map<Long, SaleLine> verifyOrderAmounts() {
        requireOrderCurrency(itemsAmount);
        requireOrderCurrency(shippingFee);
        requireOrderCurrency(totalAmount);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("승인 주문의 원천 라인이 없습니다");
        }
        Map<Long, SaleLine> saleLines = new LinkedHashMap<>();
        Money lineTotal = Money.zero(currency);
        for (Line line : lines) {
            var sale = line.sale();
            requireOrderCurrency(sale.unitPrice());
            requireOrderCurrency(line.lineAmount());
            if (saleLines.putIfAbsent(sale.lineId(), sale) != null) {
                throw new IllegalArgumentException("승인 주문 라인이 중복되었습니다");
            }
            if (!sale.unitPrice().times(sale.quantity()).equals(line.lineAmount())) {
                throw new IllegalArgumentException("주문 라인 금액이 단가·수량과 달라 v1 계산 범위를 벗어납니다");
            }
            lineTotal = lineTotal.plus(line.lineAmount());
        }
        if (!lineTotal.equals(itemsAmount) || !itemsAmount.plus(shippingFee).equals(totalAmount)) {
            throw new IllegalArgumentException("주문 금액 구성이 v1 계산 범위를 벗어납니다");
        }
        return saleLines;
    }

    private ClaimEvidence verifyRefund(RecordedRefund refund) {
        requireOrderCurrency(refund.recordedRefund());
        Money deduction = refund.returnDeduction();
        if (refund.kind() == RefundKind.CANCELLATION) {
            if (refund.restockState() != RestockState.NOT_APPLICABLE || deduction != null) {
                throw new IllegalArgumentException("취소 클레임에 반품 차감 또는 복원 상태가 있습니다");
            }
            deduction = Money.zero(currency);
        } else {
            if (refund.restockState() == RestockState.NOT_APPLICABLE || deduction == null) {
                throw new IllegalArgumentException("반품 클레임의 차감액 또는 복원 상태가 없습니다");
            }
            requireOrderCurrency(deduction);
        }
        Map<Long, RefundLine> linesById = new LinkedHashMap<>();
        for (RefundItem item : refund.lines()) {
            verifyRestockQuantity(refund.restockState(), item.restockedQuantity());
            var line = new RefundLine(refund.claimId(), item.lineId(), refund.kind(), currency, item.quantity(), item.restockedQuantity());
            var previous = linesById.putIfAbsent(item.lineId(), line);
            if (previous != null && !previous.equals(line)) {
                throw new IllegalArgumentException("동일 클레임·라인의 확정 환불 수량 또는 복원 근거가 다릅니다");
            }
        }
        return new ClaimEvidence(refund.kind(), refund.recordedRefund(), deduction, refund.restockState(), linesById);
    }

    private static void verifyRestockQuantity(RestockState state, Long quantity) {
        if (state == RestockState.NOT_REQUESTED ? !Long.valueOf(0).equals(quantity) : quantity != null) {
            throw new IllegalArgumentException("주문 원천의 복원 상태와 수량이 다릅니다");
        }
    }

    private void requireOrderCurrency(Money amount) {
        if (amount.currency() != currency) {
            throw new IllegalArgumentException("금액의 통화가 주문과 다릅니다");
        }
    }

    public record Line(SaleLine sale, Money lineAmount) {
    }

    public record RecordedRefund(
        long claimId, RefundKind kind, Money recordedRefund, Money returnDeduction, RestockState restockState, List<RefundItem> lines
    ) {

        public RecordedRefund {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(restockState, "restockState");
            lines = List.copyOf(lines);
            if (claimId <= 0 || lines.isEmpty()) {
                throw new IllegalArgumentException("확정 환불 식별자 또는 라인이 없습니다");
            }
        }
    }

    public record RefundItem(long lineId, long quantity, Long restockedQuantity) {
    }

    public enum RestockState {
        NOT_APPLICABLE, NOT_REQUESTED, UNKNOWN
    }

    private record ClaimEvidence(RefundKind kind, Money recordedRefund, Money deduction, RestockState restockState, Map<Long, RefundLine> lines) {
    }
}
