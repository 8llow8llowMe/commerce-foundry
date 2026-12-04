package com.commercefoundry.domainlayer.product.application.port.in;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockReorderExplanationResponse;
import java.time.Instant;

public interface StockReorderExplanationAdminUseCase {

    StockReorderExplanationResponse request(long skuId, Instant calculatedAt, long requestedByMemberId);
}
