package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo.SavedExplanation;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderExplanationListPort;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StockReorderExplanationListProcessor {

    private final StockReorderExplanationListPort results;

    public Map<Long, SavedExplanation> findVisible(StockReorderInfo.SuggestionList page, long requestedByMemberId) {
        if (page.stale() || page.calculatedAt() == null || page.suggestions().isEmpty()) {
            return Map.of();
        }
        var skuIds = page.suggestions().getContent().stream().map(StockReorderInfo.SuggestionItem::skuId).toList();
        return results.findVisible(page.calculatedAt(), skuIds, requestedByMemberId).entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                row -> new SavedExplanation(row.getValue().explanation(), row.getValue().generatedAt())));
    }
}
