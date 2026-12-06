package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse;
import java.time.Instant;

public interface OrderOverdueFulfillmentInternalUseCase {

    OrderOverdueFulfillmentInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int limit);
}
