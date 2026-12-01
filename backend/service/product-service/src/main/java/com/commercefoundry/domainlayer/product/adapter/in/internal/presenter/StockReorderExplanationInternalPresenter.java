package com.commercefoundry.domainlayer.product.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.StockReorderExplanationInputResponse;
import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import org.springframework.stereotype.Component;

@Component
public class StockReorderExplanationInternalPresenter {

    public StockReorderExplanationInputResponse toResponse(StockReorderInfo.ExplanationInput input) {
        return new StockReorderExplanationInputResponse(
            String.valueOf(input.skuId()), input.calculatedAt(), input.productName(), input.salesWindowDays(), input.safetyDays(), input.coverDays(),
            input.availableQuantity(), input.netSoldQuantity(), input.effectiveDays(), input.recentSoldQuantity(), input.previousSoldQuantity(),
            input.daysOfCover(), input.leadTimeDays(), input.leadTimeSource().name(), input.incomingQuantity(), input.reorderPointQuantity(),
            input.recommendedQuantity(), input.status().name(), input.uncertainties().stream().map(Enum::name).toList()
        );
    }
}
