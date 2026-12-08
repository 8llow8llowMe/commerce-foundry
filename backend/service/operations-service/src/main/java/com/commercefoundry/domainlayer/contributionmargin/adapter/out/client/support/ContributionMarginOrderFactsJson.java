package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support;

import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.array;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.currency;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.id;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.instant;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.required;
import static com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport.string;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.shared.commerce.Money;
import tools.jackson.databind.JsonNode;

/** sales-lines와 단일 관측의 동일한 주문·라인·환불 자료를 읽는다. */
public final class ContributionMarginOrderFactsJson {

    private ContributionMarginOrderFactsJson() {
    }

    public static ContributionMarginOrderFacts read(JsonNode node) {
        return new ContributionMarginOrderFacts(id(node.path("orderId")), id(node.path("paymentId")), instant(node.path("approvedAt")),
            currency(node.path("currency")), money(node.path("itemsAmount")), money(node.path("shippingFee")), money(node.path("totalAmount")),
            array(node.path("lines"), ContributionMarginOrderFactsJson::line),
            array(node.path("refunds"), ContributionMarginOrderFactsJson::refund));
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
            array(node.path("lines"), ContributionMarginOrderFactsJson::refundItem));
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
