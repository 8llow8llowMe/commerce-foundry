package com.commercefoundry.domainlayer.product.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.item.ReorderSuggestionAdminItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ReorderSuggestionListResponse;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.SkuReorderSettingResponse;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.persistence.dto.PageResponse;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class StockReorderAdminPresenter {

    public SkuReorderSettingResponse toSettingResponse(StockReorderInfo.Setting setting) {
        return new SkuReorderSettingResponse(String.valueOf(setting.skuId()), setting.configured(), setting.leadTimeDays(), setting.incomingQuantity(),
            setting.incomingUpdatedAt(), setting.updatedAt());
    }

    public ReorderSuggestionListResponse toSuggestionListResponse(StockReorderInfo.SuggestionList list,
                                                                   Map<Long, StockReorderInfo.SavedExplanation> explanations) {
        return new ReorderSuggestionListResponse(list.calculatedAt(), list.stale(), list.salesWindowDays(), list.defaultLeadTimeDays(), list.safetyDays(),
            list.coverDays(), PageResponse.of(list.suggestions()).map(item -> toItem(item, explanations.get(item.skuId()))));
    }

    private static ReorderSuggestionAdminItem toItem(StockReorderInfo.SuggestionItem item, StockReorderInfo.SavedExplanation explanation) {
        return new ReorderSuggestionAdminItem(String.valueOf(item.skuId()), String.valueOf(item.productId()), item.productName(), item.optionValueKey(),
            item.availableQuantity(), item.netSoldQuantity(), item.effectiveDays(), item.daysOfCover(), item.leadTimeDays(), item.leadTimeSource().toMetadata(),
            item.incomingQuantity(), item.reorderPointQuantity(), item.recommendedQuantity(), item.recentSoldQuantity(), item.previousSoldQuantity(),
            item.status().toMetadata(), item.uncertainties().stream().map(StockReorderPolicy.Uncertainty::toMetadata).toList(), item.optionName(),
            explanation == null ? null : explanation.explanation(), explanation == null ? null : explanation.generatedAt());
    }
}
