package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.StockReorderExplanationInputResponse;
import java.time.Instant;

public interface StockReorderExplanationInternalUseCase {

    StockReorderExplanationInputResponse getExplanationInput(long skuId, Instant calculatedAt);
}
