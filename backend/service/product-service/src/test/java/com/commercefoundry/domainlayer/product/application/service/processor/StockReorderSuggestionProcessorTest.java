package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductOptionRepositoryPort;
import com.commercefoundry.domainlayer.product.application.port.out.ReorderSnapshotPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderQueryResult;
import com.commercefoundry.domainlayer.product.domain.model.OptionGroup;
import com.commercefoundry.domainlayer.product.domain.model.OptionValue;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.properties.StockReorderProperties;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;

@ExtendWith(MockitoExtension.class)
class StockReorderSuggestionProcessorTest {

    @Mock private ReorderSnapshotPort snapshots;
    @Mock private ProductOptionRepositoryPort options;
    @Mock private StockReorderProperties properties;
    @Mock private Clock clock;
    @InjectMocks private StockReorderSuggestionProcessor processor;

    @Test
    void emptyAndMalformedKeysDoNotReadOptionsOrBreakThePage() {
        given(snapshots.findSuggestions(null, 0, 20)).willReturn(new PageImpl<>(List.of(row(1, ""), row(2, "22,11"), row(3, "x"))));

        var result = processor.getSuggestions(null, 0, 20);

        assertThat(result.suggestions().getContent()).extracting(StockReorderInfo.SuggestionItem::optionName)
            .containsExactly(null, "알 수 없는 옵션", "알 수 없는 옵션");
        verifyNoInteractions(options);
    }

    @Test
    void unknownAndForeignOptionsAreShownOnceAfterKnownNames() {
        given(snapshots.findSuggestions(null, 0, 20)).willReturn(new PageImpl<>(List.of(row(1, "11,22,33,44,55"))));
        given(options.findValuesByIds(Set.of(11L, 22L, 33L, 44L, 55L))).willReturn(List.of(
            new OptionValue(11, 1, 100, "빨강", 0, null),
            new OptionValue(22, 2, 100, "소속 불일치", 0, null),
            new OptionValue(33, 1, 200, "다른 상품 값", 0, null),
            new OptionValue(44, 3, 100, "그룹 누락", 0, null)));
        given(options.findGroupsByIds(Set.of(1L, 2L, 3L))).willReturn(List.of(
            new OptionGroup(1, 100, "색상", 0, null),
            new OptionGroup(2, 200, "다른 상품 그룹", 1, null)));

        var result = processor.getSuggestions(null, 0, 20);

        assertThat(result.suggestions().getContent()).extracting(StockReorderInfo.SuggestionItem::optionName)
            .containsExactly("색상: 빨강 · 알 수 없는 옵션");
    }

    private static StockReorderQueryResult.SuggestionRow row(long skuId, String key) {
        return new StockReorderQueryResult.SuggestionRow(skuId, 100, "상품", key, 3, 5, 28, 2L, 14, StockReorderPolicy.LeadTimeSource.SKU,
            null, 8L, 10L, 1, 0, StockReorderPolicy.Status.REORDER_NOW, "");
    }
}
