package com.commercefoundry.domainlayer.product.application.info;

import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Page;

public final class StockReorderInfo {

    /** 미설정이면 configured=false 이고 나머지 값은 null 이다. */
    public record Setting(long skuId, boolean configured, Integer leadTimeDays, Long incomingQuantity, Instant incomingUpdatedAt, Instant updatedAt) {
    }

    /** 재계산 한 번의 결과. 다른 인스턴스가 계산 중이거나 더 새 스냅숏이 있으면 replaced=false 이고 스냅숏은 그대로다. */
    public record Recalculation(Instant calculatedAt, boolean replaced, int skuCount, SkipReason skipReason) {
    }

    public enum SkipReason {
        NONE,
        BUSY,
        STALE
    }

    /** 추천 목록 한 행. 원가 · 공급처는 싣지 않는다. */
    public record SuggestionItem(
        long skuId, long productId, String productName, String optionValueKey, String optionName, long availableQuantity, long netSoldQuantity,
        int effectiveDays,
        Long daysOfCover, Integer leadTimeDays, StockReorderPolicy.LeadTimeSource leadTimeSource, Long incomingQuantity, Long reorderPointQuantity,
        Long recommendedQuantity, long recentSoldQuantity, long previousSoldQuantity, StockReorderPolicy.Status status,
        List<StockReorderPolicy.Uncertainty> uncertainties
    ) {
    }

    /** 현재 추천 행에 붙일 수 있는 보관 설명과 생성 시각. */
    public record SavedExplanation(String explanation, Instant generatedAt) {
    }

    /** 설명 입력 전용 스냅숏 수치와 조회 시점 상품명. */
    public record ExplanationInput(
        long skuId, Instant calculatedAt, String productName, int salesWindowDays, int safetyDays, int coverDays,
        long availableQuantity, long netSoldQuantity, int effectiveDays, long recentSoldQuantity, long previousSoldQuantity,
        Long daysOfCover, Integer leadTimeDays, StockReorderPolicy.LeadTimeSource leadTimeSource, Long incomingQuantity, Long reorderPointQuantity,
        Long recommendedQuantity, StockReorderPolicy.Status status, List<StockReorderPolicy.Uncertainty> uncertainties
    ) {
    }

    /**
     * 추천 목록. 아직 계산 전이면 calculatedAt · 계산 설정이 null 이고 stale=true, 빈 페이지다.
     *
     * @param stale 계산 전이거나 마지막 계산이 {@code stock.reorder.stale-after} 보다 오래됐다
     */
    public record SuggestionList(
        Instant calculatedAt, boolean stale, Integer salesWindowDays, Integer defaultLeadTimeDays, Integer safetyDays, Integer coverDays,
        Page<SuggestionItem> suggestions
    ) {
    }

    private StockReorderInfo() {
    }
}
