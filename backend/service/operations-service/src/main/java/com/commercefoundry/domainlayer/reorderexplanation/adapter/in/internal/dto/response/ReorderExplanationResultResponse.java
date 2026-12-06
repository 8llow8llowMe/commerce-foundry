package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response;

import java.util.List;

public record ReorderExplanationResultResponse(String calculatedAt, List<Item> items) {

    public record Item(String skuId, String explanation, String generatedAt) {
    }
}
