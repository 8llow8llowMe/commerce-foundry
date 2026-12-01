package com.commercefoundry.domainlayer.product.application.port.out.query;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;

/** 재주문 추천 집계 조회 결과. 수량 합은 구간별로 이미 더한 값이다. */
public final class StockReorderQueryResult {

    /** SKU별 기간 합계와 최근 7일 · 직전 7일 합계. */
    public record Sales(long skuId, long windowQuantity, long recentQuantity, long previousQuantity) {
    }

    /** 계산 대상 SKU — 삭제 안 된 상품이고 재고 관리(또는 재고 행 없음 = 수량 0) SKU 만. */
    public record Candidate(long skuId, Instant skuCreatedAt, long availableQuantity) {
    }

    /** 스냅숏 상태 행 — 마지막 계산 시각과 그때 쓴 설정. */
    public record SnapshotState(Instant calculatedAt, int salesWindowDays, Integer defaultLeadTimeDays, int safetyDays, int coverDays) {
    }

    /** 스냅숏 한 행 + 표시용 상품명 · 옵션. 불확실성은 저장된 쉼표 목록 그대로다. 원가 · 공급처는 싣지 않는다. */
    public record SuggestionRow(
        long skuId, long productId, String productName, String optionValueKey, long availableQuantity, long netSoldQuantity, int effectiveDays,
        Long daysOfCover, Integer leadTimeDays, StockReorderPolicy.LeadTimeSource leadTimeSource, Long incomingQuantity, Long reorderPointQuantity,
        Long recommendedQuantity, long recentSoldQuantity, long previousSoldQuantity, StockReorderPolicy.Status status, String uncertainties
    ) {
    }

    /** 설명 입력 조회용 스냅숏 한 행. 상품명만 현재 카탈로그에서 읽는다. */
    public record ExplanationRow(
        long skuId, String productName, long availableQuantity, long netSoldQuantity, int effectiveDays, long recentSoldQuantity, long previousSoldQuantity,
        Long daysOfCover, Integer leadTimeDays, StockReorderPolicy.LeadTimeSource leadTimeSource, Long incomingQuantity, Long reorderPointQuantity,
        Long recommendedQuantity, StockReorderPolicy.Status status, String uncertainties
    ) {
    }

    private StockReorderQueryResult() {
    }
}
