package com.commercefoundry.domainlayer.product.adapter.out.persistence;

import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.SkuReorderSettingEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ReorderSuggestionRepository;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.SkuReorderSettingRepository;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderSourcePort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 판매 합계 · 복원 합계 · 설정 · 대상 SKU 를 각각 한 번씩 읽어 SKU별 계산 입력으로 합친다(SKU별 단건 조회 없음). */
@Component
@RequiredArgsConstructor
public class StockReorderSourceAdapter implements StockReorderSourcePort {

    static final int CHUNK = 1000;

    private final ReorderSuggestionRepository suggestionRepository;
    private final SkuReorderSettingRepository settingRepository;

    @Override
    public List<StockReorderPolicy.Source> loadSources(Instant now, int salesWindowDays) {
        Instant from = now.minus(Duration.ofDays(salesWindowDays));
        Instant recentFrom = now.minus(Duration.ofDays(StockReorderPolicy.TREND_DAYS));
        Instant previousFrom = now.minus(Duration.ofDays(StockReorderPolicy.TREND_DAYS * 2L));

        Map<Long, long[]> net = new HashMap<>();
        suggestionRepository.sumConfirmedSales(from, recentFrom, previousFrom, now).forEach(row -> add(net, row, 1));
        suggestionRepository.sumRestoredSales(from, recentFrom, previousFrom, now).forEach(row -> add(net, row, -1));
        Map<Long, SkuReorderSettingEntity> settings = settingRepository.findAll().stream()
            .collect(Collectors.toMap(SkuReorderSettingEntity::getSkuId, Function.identity()));
        Set<Long> restocked = new HashSet<>(suggestionRepository.findSkuIdsRestockedAfterIncoming());

        Set<Long> skuIds = new TreeSet<>(settings.keySet());
        net.forEach((skuId, sums) -> {
            if (sums[0] > 0) {
                skuIds.add(skuId);
            }
        });
        List<Long> ordered = List.copyOf(skuIds);
        List<StockReorderPolicy.Source> sources = new ArrayList<>(ordered.size());
        for (int start = 0; start < ordered.size(); start += CHUNK) {
            for (StockReorderQueryResult.Candidate candidate : suggestionRepository.findCandidates(ordered.subList(start, Math.min(ordered.size(), start + CHUNK)))) {
                long[] sums = net.getOrDefault(candidate.skuId(), new long[3]);
                SkuReorderSettingEntity setting = settings.get(candidate.skuId());
                sources.add(new StockReorderPolicy.Source(candidate.skuId(), candidate.skuCreatedAt(), candidate.availableQuantity(),
                    sums[0], sums[1], sums[2], setting == null ? null : setting.getLeadTimeDays(), setting == null ? null : setting.getIncomingQuantity(),
                    restocked.contains(candidate.skuId())));
            }
        }
        sources.sort(Comparator.comparingLong(StockReorderPolicy.Source::skuId));
        return sources;
    }

    private static void add(Map<Long, long[]> net, StockReorderQueryResult.Sales row, int sign) {
        long[] sums = net.computeIfAbsent(row.skuId(), id -> new long[3]);
        sums[0] += sign * row.windowQuantity();
        sums[1] += sign * row.recentQuantity();
        sums[2] += sign * row.previousQuantity();
    }
}
