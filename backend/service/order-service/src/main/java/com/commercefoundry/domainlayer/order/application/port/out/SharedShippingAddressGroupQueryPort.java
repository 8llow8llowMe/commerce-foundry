package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import java.time.Instant;
import java.util.List;

public interface SharedShippingAddressGroupQueryPort {

    /** 대표 주문 아이디 오름차순으로 최대 {@code fetchLimit} 묶음. 잘림 판정용으로 부르는 쪽이 상한 + 1 을 넘긴다. */
    List<GroupQueryResult> findGroups(SharedShippingAddressGroupQuery query, int fetchLimit);

    record GroupQueryResult(long representativeOrderId, long memberCount, Instant lastOrderedAt) {
    }
}
