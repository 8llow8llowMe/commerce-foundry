package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.properties.StockReorderProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

/** 저장된 추천 스냅숏을 읽기만 한다. 계산은 정기 재계산(R2 · R3)이 하고 조회는 집계를 다시 돌리지 않는다. */
@Component
@RequiredArgsConstructor
public class StockReorderSuggestionProcessor {

    private final ReorderSnapshotPort snapshotPort;
    private final StockReorderProperties properties;
    private final Clock clock;

    public StockReorderInfo.SuggestionList getSuggestions(StockReorderPolicy.Status status, int page, int size) {
        Optional<StockReorderQueryResult.SnapshotState> state = snapshotPort.findState();
        Page<StockReorderInfo.SuggestionItem> items = snapshotPort.findSuggestions(status, page, size).map(StockReorderSuggestionProcessor::toItem);
        if (state.isEmpty()) {
            return new StockReorderInfo.SuggestionList(null, true, null, null, null, null, items);
        }
        StockReorderQueryResult.SnapshotState snapshot = state.get();
        boolean stale = snapshot.calculatedAt().plus(properties.staleAfter()).isBefore(clock.instant());
        return new StockReorderInfo.SuggestionList(snapshot.calculatedAt(), stale, snapshot.salesWindowDays(), snapshot.defaultLeadTimeDays(),
            snapshot.safetyDays(), snapshot.coverDays(), items);
    }

    public StockReorderInfo.ExplanationInput getExplanationInput(long skuId, Instant calculatedAt) {
        var snapshot = snapshotPort.findState()
            .orElseThrow(() -> new StockReorderException(StockReorderErrorCode.EXPLANATION_INPUT_NOT_FOUND));
        if (!snapshot.calculatedAt().equals(calculatedAt)) {
            throw new StockReorderException(StockReorderErrorCode.SNAPSHOT_CHANGED);
        }

        var row = snapshotPort.findExplanationInput(skuId)
            .orElseThrow(() -> new StockReorderException(StockReorderErrorCode.EXPLANATION_INPUT_NOT_FOUND));
        return new StockReorderInfo.ExplanationInput(
            row.skuId(), snapshot.calculatedAt(), row.productName(), snapshot.salesWindowDays(), snapshot.safetyDays(), snapshot.coverDays(),
            row.availableQuantity(), row.netSoldQuantity(), row.effectiveDays(), row.recentSoldQuantity(), row.previousSoldQuantity(),
            row.daysOfCover(), row.leadTimeDays(), row.leadTimeSource(), row.incomingQuantity(), row.reorderPointQuantity(),
            row.recommendedQuantity(), row.status(), uncertainties(row.uncertainties())
        );
    }

    private static StockReorderInfo.SuggestionItem toItem(StockReorderQueryResult.SuggestionRow row) {
        return new StockReorderInfo.SuggestionItem(row.skuId(), row.productId(), row.productName(), row.optionValueKey(), row.availableQuantity(),
            row.netSoldQuantity(), row.effectiveDays(), row.daysOfCover(), row.leadTimeDays(), row.leadTimeSource(), row.incomingQuantity(),
            row.reorderPointQuantity(), row.recommendedQuantity(), row.recentSoldQuantity(), row.previousSoldQuantity(), row.status(),
            uncertainties(row.uncertainties()));
    }

    /** 저장 형식은 선언 순서 쉼표 목록이다. 모르는 코드는 버린다(배포 사이 enum 이 줄어든 경우). */
    private static List<StockReorderPolicy.Uncertainty> uncertainties(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        return Arrays.stream(stored.split(","))
            .flatMap(code -> Arrays.stream(StockReorderPolicy.Uncertainty.values()).filter(value -> value.name().equals(code.trim())))
            .toList();
    }
}
