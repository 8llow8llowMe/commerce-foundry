package com.commercefoundry.domainlayer.contributionmargin.support;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Decision;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.RecordedResult;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;

/** 원천 포트가 돌려줄 합성 승인·주문. 라인·SKU·결제 식별자는 주문 식별자에서 만든다. */
public final class ContributionMarginCohortFixtures {

    private ContributionMarginCohortFixtures() {
    }

    public static long skuIdOf(long orderId) {
        return orderId + 200;
    }

    public static long paymentIdOf(long orderId) {
        return orderId + 1_000;
    }

    /** 한 라인짜리 배송비 없는 주문. */
    public static ContributionMarginOrderFacts order(long id, Instant approvedAt, CurrencyCode currency, long price, int quantity, RecordedRefund... refunds) {
        Money unitPrice = Money.of(price, currency);
        Money items = unitPrice.times(quantity);
        var line = new SaleLine(id + 100, id + 300, skuIdOf(id), unitPrice, quantity);
        return new ContributionMarginOrderFacts(id, paymentIdOf(id), approvedAt, currency, items, Money.zero(currency), items,
            List.of(new ContributionMarginOrderFacts.Line(line, items)), List.of(refunds));
    }

    /** 결제 금액이 상품 합계보다 작은 주문. 할인 배분 근거가 없어 v1 계산 범위를 벗어난다. */
    public static ContributionMarginOrderFacts discounted(ContributionMarginOrderFacts order, long discount) {
        return new ContributionMarginOrderFacts(order.orderId(), order.paymentId(), order.approvedAt(), order.currency(), order.itemsAmount(),
            order.shippingFee(), order.totalAmount().minus(Money.of(discount, order.currency())), order.lines(), order.refunds());
    }

    public static RecordedRefund cancellation(long claimId, long orderId, int quantity, Money amount) {
        return new RecordedRefund(claimId, RefundKind.CANCELLATION, amount, null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(orderId + 100, quantity, null)));
    }

    public static RecordedRefund returnWithUnknownRestock(long claimId, long orderId, int quantity, Money amount) {
        return new RecordedRefund(claimId, RefundKind.RETURN, amount, Money.zero(amount.currency()), RestockState.UNKNOWN,
            List.of(new RefundItem(orderId + 100, quantity, null)));
    }

    public static List<Reference> references(List<ContributionMarginOrderFacts> orders) {
        return orders.stream().map(ContributionMarginCohortFixtures::reference).toList();
    }

    /** 결제 승인마다 PAID 주문이 있으면 반영, 없으면 미관측으로 답하는 주문 스냅숏. */
    public static Observation observation(Query query, List<Reference> expected, List<ContributionMarginOrderFacts> paid) {
        var paidReferences = references(paid);
        return new Observation(query, query.to().plusSeconds(1), paid, expected.stream().map(reference -> paidReferences.contains(reference)
            ? new Decision(reference, Status.APPLIED, reference.paymentId() + 1_000, RecordedResult.PAID, false, null)
            : new Decision(reference, Status.UNOBSERVED, null, null, false, null)).toList());
    }

    private static Reference reference(ContributionMarginOrderFacts order) {
        return new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency());
    }
}
