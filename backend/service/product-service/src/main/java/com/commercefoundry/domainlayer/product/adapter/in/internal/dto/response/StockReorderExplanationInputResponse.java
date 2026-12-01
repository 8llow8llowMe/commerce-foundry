package com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** 재주문 추천 설명에 쓰는 저장 스냅숏의 수치와 조회 시점 상품명. */
public record StockReorderExplanationInputResponse(
    String skuId, Instant calculatedAt, String productName, int salesWindowDays, int safetyDays, int coverDays,
    long availableQuantity, long netSoldQuantity, int effectiveDays, long recentSoldQuantity, long previousSoldQuantity,
    Long daysOfCover, Integer leadTimeDays, String leadTimeSource, Long incomingQuantity, Long reorderPointQuantity,
    Long recommendedQuantity, String status, List<String> uncertainties
) {
}
