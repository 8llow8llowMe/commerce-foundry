package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/** 거래 식별자와 승인 시각을 JSON 숫자로 암묵 변환하지 않는다. */
public record OrderContributionObservationInternalRequest(
    JsonNode from, JsonNode to, JsonNode currency, List<Reference> expectedApprovals
) {

    public OrderContributionObservationQuery toQuery() {
        if (expectedApprovals == null || expectedApprovals.size() > OrderContributionObservationQuery.MAX_APPROVALS) {
            throw invalid();
        }
        try {
            var references = new ArrayList<OrderContributionObservationQuery.Reference>(expectedApprovals.size());
            for (Reference reference : expectedApprovals) {
                if (reference == null) {
                    throw invalid();
                }
                references.add(new OrderContributionObservationQuery.Reference(id(reference.orderId()), id(reference.paymentId()),
                    instant(reference.approvedAt()), CurrencyCode.valueOf(string(reference.currency()))));
            }
            var selectedCurrency = currency == null || currency.isNull() ? null : CurrencyCode.valueOf(string(currency));
            return new OrderContributionObservationQuery(instant(from), instant(to), selectedCurrency, references);
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            throw invalid();
        }
    }

    private static long id(JsonNode node) {
        String value = string(node);
        if (!value.matches(InternalIdFormat.PATTERN)) {
            throw invalid();
        }
        return Long.parseLong(value);
    }

    private static Instant instant(JsonNode node) {
        return Instant.parse(string(node));
    }

    private static String string(JsonNode node) {
        if (node == null || !node.isString()) {
            throw invalid();
        }
        return node.stringValue();
    }

    private static OrderException invalid() {
        return new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_QUERY_INVALID);
    }

    public record Reference(JsonNode orderId, JsonNode paymentId, JsonNode approvedAt, JsonNode currency) {
    }
}
