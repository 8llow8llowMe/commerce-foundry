package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import tools.jackson.databind.JsonNode;

public record ReorderExplanationRegistrationRequest(JsonNode skuId, JsonNode calculatedAt, JsonNode requestedByMemberId) {

    public ReorderExplanationRegistrationCommand toCommand() {
        if (!positiveLong(skuId) || !positiveLong(requestedByMemberId) || calculatedAt == null || !calculatedAt.isString()) {
            throw new ReorderExplanationException(ReorderExplanationErrorCode.INVALID_REQUEST);
        }
        try {
            return new ReorderExplanationRegistrationCommand(skuId.longValue(), Instant.parse(calculatedAt.stringValue()), requestedByMemberId.longValue());
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw new ReorderExplanationException(ReorderExplanationErrorCode.INVALID_REQUEST);
        }
    }

    private static boolean positiveLong(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0;
    }
}
