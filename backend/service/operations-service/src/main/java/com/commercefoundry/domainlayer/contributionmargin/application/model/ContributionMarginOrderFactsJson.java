package com.commercefoundry.domainlayer.contributionmargin.application.model;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.array;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.currency;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.id;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.instant;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.required;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceJson.string;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.shared.commerce.Money;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * sales-lines, 단일 관측과 고정 증거 v1이 함께 쓰는 주문·라인·환불 형식.
 * 주문 응답 형식을 바꿀 때는 이미 고정된 증거 v1의 해석이 달라지지 않도록 증거용 reader를 분리한다.
 */
public final class ContributionMarginOrderFactsJson {

    private ContributionMarginOrderFactsJson() {
    }

    public static ContributionMarginOrderFacts read(JsonNode node) {
        return new ContributionMarginOrderFacts(id(node.path("orderId")), id(node.path("paymentId")), instant(node.path("approvedAt")),
            currency(node.path("currency")), money(node.path("itemsAmount")), money(node.path("shippingFee")), money(node.path("totalAmount")),
            array(node.path("lines"), ContributionMarginOrderFactsJson::line),
            array(node.path("refunds"), ContributionMarginOrderFactsJson::refund));
    }

    /** {@link #read}가 같은 값으로 되읽는 필드만 쓴다. */
    static void write(ObjectNode node, ContributionMarginOrderFacts order) {
        node.put("orderId", Long.toString(order.orderId())).put("paymentId", Long.toString(order.paymentId()))
            .put("approvedAt", order.approvedAt().toString()).put("currency", order.currency().name());
        write(node.putObject("itemsAmount"), order.itemsAmount());
        write(node.putObject("shippingFee"), order.shippingFee());
        write(node.putObject("totalAmount"), order.totalAmount());
        var lines = node.putArray("lines");
        order.lines().forEach(line -> write(lines.addObject(), line));
        var refunds = node.putArray("refunds");
        order.refunds().forEach(refund -> write(refunds.addObject(), refund));
    }

    private static void write(ObjectNode node, Line line) {
        var sale = line.sale();
        node.put("lineId", Long.toString(sale.lineId())).put("productId", Long.toString(sale.productId()))
            .put("skuId", sale.skuId() == null ? null : sale.skuId().toString()).put("quantity", sale.quantity());
        write(node.putObject("unitPrice"), sale.unitPrice());
        write(node.putObject("lineAmount"), line.lineAmount());
    }

    private static void write(ObjectNode node, RecordedRefund refund) {
        node.put("claimId", Long.toString(refund.claimId())).put("kind", refund.kind().name()).put("restockState", refund.restockState().name());
        write(node.putObject("recordedRefund"), refund.recordedRefund());
        if (refund.returnDeduction() == null) {
            node.putNull("returnDeduction");
        } else {
            write(node.putObject("returnDeduction"), refund.returnDeduction());
        }
        var lines = node.putArray("lines");
        refund.lines().forEach(item -> lines.addObject().put("lineId", Long.toString(item.lineId())).put("quantity", item.quantity())
            .put("restockedQuantity", item.restockedQuantity()));
    }

    private static void write(ObjectNode node, Money money) {
        node.put("amount", money.amount()).put("currency", money.currency().name());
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
