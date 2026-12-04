package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;

public interface OrderContributionSourceInternalUseCase {

    OrderContributionSourceInternalResponse read(OrderContributionSourceQuery query);
}
