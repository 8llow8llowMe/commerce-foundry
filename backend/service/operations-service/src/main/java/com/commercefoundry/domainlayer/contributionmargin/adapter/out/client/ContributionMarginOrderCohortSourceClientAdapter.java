package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.currency;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.id;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.instant;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.required;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.string;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderCohortSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderCohortSourceClient.ApprovalReference;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderCohortSourceClient.ObservationRequest;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginOrderFactsJson;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.shared.commerce.Money;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class ContributionMarginOrderCohortSourceClientAdapter implements ContributionMarginOrderCohortSourcePort {

    private final ContributionMarginOrderCohortSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public Observation observe(Query query, List<Reference> expectedApprovals) {
        if (query == null || expectedApprovals == null || expectedApprovals.size() > MAX_APPROVALS) {
            throw rejected();
        }
        var expected = new ArrayList<>(expectedApprovals);
        var request = ObservationRequest.of(query, requestReferences(query, expected));
        var body = support.jsonBody("order-service", "ORDER_067", () -> client.observe(request));
        try {
            return observation(query, expected, body);
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw rejected();
        }
    }

    private static List<ApprovalReference> requestReferences(Query query, List<Reference> expected) {
        Set<Long> seen = new HashSet<>();
        return expected.stream().map(reference -> {
            if (reference == null || reference.orderId() <= 0 || reference.paymentId() <= 0 || reference.currency() == null
                || !query.contains(reference.approvedAt()) || (query.currency() != null && reference.currency() != query.currency())
                || !seen.add(reference.paymentId())) {
                throw rejected();
            }
            return new ApprovalReference(Long.toString(reference.orderId()), Long.toString(reference.paymentId()), reference.approvedAt().toString(),
                reference.currency().name());
        }).toList();
    }

    private static Observation observation(Query query, List<Reference> expected, JsonNode body) {
        var echoedCurrency = required(body, "currency");
        var started = instant(body.path("readStartedAt"));
        var paidNodes = body.path("paidOrders");
        var decisionNodes = body.path("expectedDecisions");
        if (!query.from().equals(instant(body.path("from"))) || !query.to().equals(instant(body.path("to")))
            || query.currency() != (echoedCurrency.isNull() ? null : currency(echoedCurrency)) || started.isBefore(query.to())
            || !paidNodes.isArray() || paidNodes.size() > MAX_APPROVALS || !decisionNodes.isArray() || decisionNodes.size() != expected.size()) {
            throw rejected();
        }

        List<ContributionMarginOrderFacts> paidOrders = new ArrayList<>(paidNodes.size());
        Map<Long, Reference> paidByPayment = new HashMap<>();
        Set<Long> paidOrderIds = new HashSet<>();
        for (var node : paidNodes) {
            var order = ContributionMarginOrderFactsJson.read(node);
            if (!query.contains(order.approvedAt()) || (query.currency() != null && order.currency() != query.currency())
                || !paidOrderIds.add(order.orderId())
                || paidByPayment.putIfAbsent(order.paymentId(), new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency())) != null) {
                throw rejected();
            }
            verifyOrderFacts(order);
            paidOrders.add(order);
        }

        List<Decision> decisions = new ArrayList<>(expected.size());
        Set<Long> decisionRowIds = new HashSet<>();
        for (int index = 0; index < expected.size(); index++) {
            var reference = expected.get(index);
            var decision = decision(decisionNodes.get(index), reference, paidByPayment.get(reference.paymentId()));
            if (decision.orderPaymentId() != null && !decisionRowIds.add(decision.orderPaymentId())) {
                throw rejected();
            }
            decisions.add(decision);
        }
        return new Observation(query, started, paidOrders, decisions);
    }

    private static Decision decision(JsonNode node, Reference expected, Reference paid) {
        var reference = node.path("reference");
        var echoed = new Reference(id(reference.path("orderId")), id(reference.path("paymentId")), instant(reference.path("approvedAt")),
            currency(reference.path("currency")));
        var status = Status.valueOf(string(node.path("status")));
        var idNode = required(node, "orderPaymentId");
        var resultNode = required(node, "recordedResult");
        var restoredNode = required(node, "reservationRestoredAt");
        var claimNode = node.path("reservationRestorationClaimRecorded");
        if (!expected.equals(echoed) || !claimNode.isBoolean()) {
            throw rejected();
        }
        Long orderPaymentId = idNode.isNull() ? null : id(idNode);
        var result = resultNode.isNull() ? null : RecordedResult.valueOf(string(resultNode));
        var restoredAt = restoredNode.isNull() ? null : instant(restoredNode);
        boolean claim = claimNode.booleanValue();
        boolean exactPaid = expected.equals(paid);
        boolean hasEvidence = orderPaymentId != null || result != null || claim || restoredAt != null;
        boolean valid = switch (status) {
            case APPLIED -> exactPaid && orderPaymentId != null && result == RecordedResult.PAID && !claim && restoredAt == null;
            case REJECTION_RECORDED -> paid == null && orderPaymentId != null && result != null && result != RecordedResult.PAID
                && (!claim || result == RecordedResult.REJECTED_ORDER_CANCELED || result == RecordedResult.REJECTED_PAYMENT_NOT_DONE)
                && (restoredAt == null || claim);
            case REFERENCE_MISMATCH -> !exactPaid && !hasEvidence;
            case UNOBSERVED -> paid == null && !hasEvidence;
        };
        if (!valid) {
            throw rejected();
        }
        return new Decision(expected, status, orderPaymentId, result, claim, restoredAt);
    }

    /** 주문 원천이 보장하는 합계와 연결만 확인하고 공헌이익 계산 적격성은 판정하지 않는다. */
    private static void verifyOrderFacts(ContributionMarginOrderFacts order) {
        verifyCurrency(order, order.itemsAmount());
        verifyCurrency(order, order.shippingFee());
        verifyCurrency(order, order.totalAmount());
        if (order.lines().isEmpty() || order.totalAmount().isZero()
            || order.totalAmount().amount() - order.itemsAmount().amount() != order.shippingFee().amount()) {
            throw rejected();
        }
        Map<Long, Long> remainingByLine = new HashMap<>();
        long remainingItems = order.itemsAmount().amount();
        for (var line : order.lines()) {
            var sale = line.sale();
            verifyCurrency(order, sale.unitPrice());
            verifyCurrency(order, line.lineAmount());
            if (remainingByLine.putIfAbsent(sale.lineId(), sale.quantity()) != null || line.lineAmount().amount() > remainingItems) {
                throw rejected();
            }
            remainingItems -= line.lineAmount().amount();
        }
        if (remainingItems != 0) {
            throw rejected();
        }
        verifyRefunds(order, remainingByLine);
    }

    private static void verifyRefunds(ContributionMarginOrderFacts order, Map<Long, Long> remainingByLine) {
        long remainingAmount = order.totalAmount().amount();
        Set<Long> claims = new HashSet<>();
        for (var refund : order.refunds()) {
            verifyCurrency(order, refund.recordedRefund());
            var state = refund.restockState();
            var deduction = refund.returnDeduction();
            boolean cancellation = refund.kind() == RefundKind.CANCELLATION;
            if (!claims.add(refund.claimId()) || cancellation != (state == RestockState.NOT_APPLICABLE)
                || cancellation != (deduction == null) || refund.recordedRefund().amount() > remainingAmount) {
                throw rejected();
            }
            remainingAmount -= refund.recordedRefund().amount();
            if (deduction != null) {
                verifyCurrency(order, deduction);
                if (deduction.amount() > remainingAmount) {
                    throw rejected();
                }
                remainingAmount -= deduction.amount();
            }

            Set<Long> lines = new HashSet<>();
            for (var item : refund.lines()) {
                var remaining = remainingByLine.get(item.lineId());
                boolean restockMatches = state == RestockState.NOT_REQUESTED ? Long.valueOf(0).equals(item.restockedQuantity())
                    : item.restockedQuantity() == null;
                if (remaining == null || item.quantity() <= 0 || item.quantity() > remaining || !lines.add(item.lineId()) || !restockMatches) {
                    throw rejected();
                }
                remainingByLine.put(item.lineId(), remaining - item.quantity());
            }
        }
    }

    private static void verifyCurrency(ContributionMarginOrderFacts order, Money amount) {
        if (amount.currency() != order.currency()) {
            throw rejected();
        }
    }
}
