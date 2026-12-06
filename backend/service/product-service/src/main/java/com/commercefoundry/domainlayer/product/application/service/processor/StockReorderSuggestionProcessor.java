package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.SkuOptionKey;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.properties.StockReorderProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 저장된 추천 스냅숏과 조회 시점 표시명을 읽는다. 계산은 정기 재계산(R2 · R3)이 하고 조회는 집계를 다시 돌리지 않는다. */
@Component
@RequiredArgsConstructor
public class StockReorderSuggestionProcessor {

    private static final String UNKNOWN_OPTION = "알 수 없는 옵션";

    private final ReorderSnapshotPort snapshotPort;
    private final ProductOptionRepositoryPort optionPort;
    private final StockReorderProperties properties;
    private final Clock clock;

    /** 상태 행 · 목록 · count · 옵션을 같은 스냅숏에서 물질화한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StockReorderInfo.SuggestionList getSuggestions(StockReorderPolicy.Status status, int page, int size) {
        Optional<StockReorderQueryResult.SnapshotState> state = snapshotPort.findState();
        Page<StockReorderInfo.SuggestionItem> items = withOptionNames(snapshotPort.findSuggestions(status, page, size));
        if (state.isEmpty()) {
            return new StockReorderInfo.SuggestionList(null, true, null, null, null, null, items);
        }
        StockReorderQueryResult.SnapshotState snapshot = state.get();
        boolean stale = isStale(snapshot.calculatedAt());
        return new StockReorderInfo.SuggestionList(snapshot.calculatedAt(), stale, snapshot.salesWindowDays(), snapshot.defaultLeadTimeDays(),
            snapshot.safetyDays(), snapshot.coverDays(), items);
    }

    /** 다른 서비스의 응답을 기다리는 사이 교체되거나 만료된 세대의 설명은 붙이지 않는다. */
    @Transactional(readOnly = true)
    public boolean isFreshGeneration(Instant calculatedAt) {
        return snapshotPort.findState().filter(state -> state.calculatedAt().equals(calculatedAt))
            .filter(state -> !isStale(state.calculatedAt())).isPresent();
    }

    private boolean isStale(Instant calculatedAt) {
        return calculatedAt.plus(properties.staleAfter()).isBefore(clock.instant());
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

    private Page<StockReorderInfo.SuggestionItem> withOptionNames(Page<StockReorderQueryResult.SuggestionRow> rows) {
        Map<Long, List<Long>> optionValueIdsBySku = new HashMap<>();
        for (var row : rows) {
            try {
                optionValueIdsBySku.put(row.skuId(), SkuOptionKey.fromStored(row.optionValueKey()).valueIds());
            } catch (IllegalStateException ignored) {
                // 잘못된 조합 키는 해당 행만 알 수 없는 옵션으로 표시한다.
            }
        }

        var optionValueIds = optionValueIdsBySku.values().stream().flatMap(List::stream).collect(Collectors.toSet());
        Map<Long, OptionValue> values = optionValueIds.isEmpty() ? Map.of() : optionPort.findValuesByIds(optionValueIds).stream()
            .collect(Collectors.toMap(OptionValue::id, Function.identity()));
        var optionGroupIds = values.values().stream().map(OptionValue::optionGroupId).collect(Collectors.toSet());
        Map<Long, OptionGroup> groups = optionGroupIds.isEmpty() ? Map.of() : optionPort.findGroupsByIds(optionGroupIds).stream()
            .collect(Collectors.toMap(OptionGroup::id, Function.identity()));

        return rows.map(row -> toItem(row, optionName(row.productId(), optionValueIdsBySku.get(row.skuId()), values, groups)));
    }

    private static String optionName(long productId, List<Long> optionValueIds, Map<Long, OptionValue> values, Map<Long, OptionGroup> groups) {
        if (optionValueIds == null) {
            return UNKNOWN_OPTION;
        }
        if (optionValueIds.isEmpty()) {
            return null;
        }

        List<NamedOption> namedOptions = new ArrayList<>();
        for (long id : optionValueIds) {
            OptionValue value = values.get(id);
            OptionGroup group = value == null ? null : groups.get(value.optionGroupId());
            if (group != null && value.productId() == productId && group.productId() == productId) {
                namedOptions.add(new NamedOption(group, value));
            }
        }
        // 어드민 상품 상세와 같은 순서이며 은퇴한 그룹과 값도 이름을 표시한다.
        namedOptions.sort(Comparator.comparingInt((NamedOption option) -> option.group().displayOrder()).thenComparingLong(option -> option.group().id()));
        List<String> parts = new ArrayList<>();
        namedOptions.forEach(option -> parts.add(option.group().name() + ": " + option.value().name()));
        if (namedOptions.size() < optionValueIds.size()) {
            parts.add(UNKNOWN_OPTION);
        }
        return String.join(" · ", parts);
    }

    private record NamedOption(OptionGroup group, OptionValue value) {
    }

    private static StockReorderInfo.SuggestionItem toItem(StockReorderQueryResult.SuggestionRow row, String optionName) {
        return new StockReorderInfo.SuggestionItem(row.skuId(), row.productId(), row.productName(), row.optionValueKey(), optionName,
            row.availableQuantity(), row.netSoldQuantity(), row.effectiveDays(), row.daysOfCover(), row.leadTimeDays(), row.leadTimeSource(), row.incomingQuantity(),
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
