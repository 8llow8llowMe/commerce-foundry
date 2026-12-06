package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

public record ReorderExplanationResultRequest(JsonNode skuIds, JsonNode calculatedAt, JsonNode requestedByMemberId) {

    public ReorderExplanationResultQuery toQuery() {
        if (skuIds == null || !skuIds.isArray() || skuIds.size() > ReorderExplanationResultQuery.MAX_SKU_IDS
            || !positiveLong(requestedByMemberId) || calculatedAt == null || !calculatedAt.isString()) {
            throw invalidRequest();
        }

        List<Long> ids = new ArrayList<>(skuIds.size());
        for (JsonNode id : skuIds) {
            if (!positiveLong(id)) {
                throw invalidRequest();
            }
            ids.add(id.longValue());
        }
        try {
            return new ReorderExplanationResultQuery(ids, Instant.parse(calculatedAt.stringValue()), requestedByMemberId.longValue());
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw invalidRequest();
        }
    }

    private static boolean positiveLong(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0;
    }

    private static ReorderExplanationException invalidRequest() {
        return new ReorderExplanationException(ReorderExplanationErrorCode.INVALID_REQUEST);
    }
}
