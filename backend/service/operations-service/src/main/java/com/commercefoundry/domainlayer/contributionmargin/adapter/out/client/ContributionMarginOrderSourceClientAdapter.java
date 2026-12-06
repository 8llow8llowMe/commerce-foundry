package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.ContributionMarginOrderSourceClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import feign.FeignException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ContributionMarginOrderSourceClientAdapter implements ContributionMarginOrderSourcePort {

    private static final String INCONSISTENT_ORDER = "ORDER_067";

    private final ContributionMarginOrderSourceClient client;
    private final ContributionMarginSourceInternalResponseSupport support;
    private final ObjectReader responseReader;

    public ContributionMarginOrderSourceClientAdapter(
        ContributionMarginOrderSourceClient client, ContributionMarginSourceInternalResponseSupport support, JsonMapper mapper
    ) {
        this.client = client;
        this.support = support;
        this.responseReader = mapper.readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @Override
    public Page findOrders(Query query, Cursor after) {
        String response = support.body("order-service", () -> request(query, after));
        try {
            var body = successfulBody(response);
            var next = required(body, "next");
            return new Page(array(body.path("orders"), ContributionMarginOrderSourceClientAdapter::order),
                next.isNull() ? null : new Cursor(instant(next.path("approvedAt")), id(next.path("approvalId"))));
        } catch (JacksonException | IllegalArgumentException | DateTimeParseException exception) {
            throw rejected();
        }
    }

    private Response<String> request(Query query, Cursor after) {
        try {
            String response = client.findOrders(query.from().toString(), query.to().toString(), query.currency() == null ? null : query.currency().name(),
                PAGE_SIZE, after == null ? null : after.approvedAt().toString(), after == null ? null : Long.toString(after.approvalId()));
            // 원격 봉투는 중복 필드를 확인할 때까지 원문으로 전달한다.
            return Response.success(response);
        } catch (FeignException.InternalServerError exception) {
            if (isInconsistentOrder(exception)) {
                // 주문 소유 원자료 모순은 고정 실패 봉투로 넘겨 장애율에서 제외한다.
                return Response.fail(INCONSISTENT_ORDER, null);
            }
            throw exception;
        }
    }

    private boolean isInconsistentOrder(FeignException.InternalServerError exception) {
        try {
            JsonNode body = responseReader.readValue(exception.contentUTF8());
            if (body == null) {
                return false;
            }
            var header = body.path("dataHeader");
            var success = header.path("success");
            var code = header.path("resultCode");
            return success.isBoolean() && !success.booleanValue() && code.isString() && INCONSISTENT_ORDER.equals(code.stringValue());
        } catch (JacksonException invalidBody) {
            return false;
        }
    }

    private JsonNode successfulBody(String response) {
        JsonNode envelope = responseReader.readValue(response);
        if (envelope == null) {
            throw rejected();
        }
        var success = envelope.path("dataHeader").path("success");
        var body = envelope.path("dataBody");
        if (!success.isBoolean() || !success.booleanValue() || !body.isObject()) {
            throw rejected();
        }
        return body;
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

    private static CurrencyCode currency(JsonNode node) {
        return CurrencyCode.valueOf(string(node));
    }

    private static Instant instant(JsonNode node) {
        return Instant.parse(string(node));
    }

    private static long id(JsonNode node) {
        String text = string(node);
        long id = Long.parseLong(text);
        if (id <= 0 || !Long.toString(id).equals(text)) {
            throw rejected();
        }
        return id;
    }

    private static int quantity(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw rejected();
        }
        return node.intValue();
    }

    private static String string(JsonNode node) {
        if (!node.isString()) {
            throw rejected();
        }
        return node.stringValue();
    }

    private static JsonNode required(JsonNode object, String name) {
        var node = object.path(name);
        if (node.isMissingNode()) {
            throw rejected();
        }
        return node;
    }

    private static <T> List<T> array(JsonNode node, Function<JsonNode, T> map) {
        if (!node.isArray()) {
            throw rejected();
        }
        List<T> items = new ArrayList<>();
        node.forEach(item -> items.add(map.apply(item)));
        return items;
    }

    private static ContributionMarginSourceFailure rejected() {
        return new ContributionMarginSourceFailure(Kind.REJECTED);
    }
}
