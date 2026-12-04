package com.commercefoundry.domainlayer.product.application.port.out;

import java.time.Instant;

public interface StockReorderExplanationJobPort {

    long register(long skuId, Instant calculatedAt, long requestedByMemberId);
}
