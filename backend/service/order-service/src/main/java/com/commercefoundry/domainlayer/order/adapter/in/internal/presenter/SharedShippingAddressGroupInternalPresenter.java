package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.SharedShippingAddressGroupInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.SharedShippingAddressGroupInternalResponse.Group;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo;
import org.springframework.stereotype.Component;

@Component
public class SharedShippingAddressGroupInternalPresenter {

    public SharedShippingAddressGroupInternalResponse toResponse(SharedShippingAddressGroupInfo info) {
        var groups = info.groups().stream()
            .map(row -> new Group(Long.toString(row.representativeOrderId()), row.memberCount(), row.lastOrderedAt()))
            .toList();
        return new SharedShippingAddressGroupInternalResponse(groups, info.truncated());
    }
}
