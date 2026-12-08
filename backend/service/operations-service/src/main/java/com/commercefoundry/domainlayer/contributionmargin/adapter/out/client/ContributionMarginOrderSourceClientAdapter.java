package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.array;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.currency;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.id;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.instant;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.required;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.string;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import com.commercefoundry.shared.commerce.Money;
import java.time.format.DateTimeParseException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class ContributionMarginOrderSourceClientAdapter implements ContributionMarginOrderSourcePort {

    private static final String INCONSISTENT_ORDER = "ORDER_067";

    private final ContributionMarginOrderSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public Page findOrders(Query query, Cursor after) {
        var body = support.jsonBody("order-service", INCONSISTENT_ORDER, () -> client.findOrders(query.from().toString(), query.to().toString(),
            query.currency() == null ? null : query.currency().name(), PAGE_SIZE, after == null ? null : after.approvedAt().toString(),
            after == null ? null : Long.toString(after.approvalId())));
        try {
            var next = required(body, "next");
            return new Page(array(body.path("orders"), ContributionMarginOrderSourceClientAdapter::order),
                next.isNull() ? null : new Cursor(instant(next.path("approvedAt")), id(next.path("approvalId"))));
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            throw rejected();
        }
    }

    private static ContributionMarginOrderFacts order(JsonNode node) {
        return new ContributionMarginOrderFacts(id(node.path("orderId")), id(node.path("paymentId")), instant(node.path("approvedAt")),
            currency(node.path("currency")), money(node.path("itemsAmount")), money(node.path("shippingFee")), money(node.path("totalAmount")),
            array(node.path("lines"), ContributionMarginOrderSourceClientAdapter::line),
            array(node.path("refunds"), ContributionMarginOrderSourceClientAdapter::refund));
    }

    private static Line line(JsonNode node) {
        var skuId = required(node, "skuId");
        var sale = new SaleLine(id(node.path("lineId")), id(node.path("productId")), skuId.isNull() ? null : id(skuId),
            money(node.path("unitPrice")), quantity(node.path("quantity")));
        return new Line(sale, money(node.path("lineAmount")));
    }

    private static RecordedRefund refund(JsonNode node) {
        var deduction = required(node, "returnDeduction");
        return new RecordedRefund(id(node.path("claimId")), RefundKind.valueOf(string(node.path("kind"))), money(node.path("recordedRefund")),
            deduction.isNull() ? null : money(deduction), RestockState.valueOf(string(node.path("restockState"))),
            array(node.path("lines"), ContributionMarginOrderSourceClientAdapter::refundItem));
    }

    private static RefundItem refundItem(JsonNode node) {
        var restocked = required(node, "restockedQuantity");
        return new RefundItem(id(node.path("lineId")), quantity(node.path("quantity")), restocked.isNull() ? null : (long) quantity(restocked));
    }

    private static Money money(JsonNode node) {
        var amount = node.path("amount");
        if (!amount.isIntegralNumber() || !amount.canConvertToLong()) {
            throw rejected();
        }
        return Money.of(amount.longValue(), currency(node.path("currency")));
    }

    private static int quantity(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw rejected();
        }
        return node.intValue();
    }
}
