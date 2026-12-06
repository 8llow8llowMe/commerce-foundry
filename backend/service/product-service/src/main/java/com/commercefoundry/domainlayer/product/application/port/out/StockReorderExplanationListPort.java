package com.commercefoundry.domainlayer.product.application.port.out;

import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderExplanationQueryResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public interface StockReorderExplanationListPort {

    Map<Long, StockReorderExplanationQueryResult> findVisible(Instant calculatedAt, List<Long> skuIds, long requestedByMemberId);
}
