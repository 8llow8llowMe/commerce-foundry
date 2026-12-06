package com.commercefoundry.domainlayer.reorderexplanation.application.command;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;

public record ReorderExplanationResultQuery(List<Long> skuIds, Instant calculatedAt, long requestedByMemberId) {

    public static final int MAX_SKU_IDS = 100;

    public ReorderExplanationResultQuery {
        if (skuIds == null || skuIds.isEmpty() || skuIds.size() > MAX_SKU_IDS
            || skuIds.stream().anyMatch(id -> id == null || id <= 0) || new HashSet<>(skuIds).size() != skuIds.size()
            || calculatedAt == null || calculatedAt.getNano() % 1_000 != 0 || requestedByMemberId <= 0) {
            throw new IllegalArgumentException("재주문 설명 조회 조건이 올바르지 않습니다.");
        }
        skuIds = List.copyOf(skuIds);
    }
}
