package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.SharedShippingAddressGroupInternalResponse;
import java.time.Instant;

/** operations-service 가 주문 생성 시각 범위로 같은 배송지 묶음을 읽는 internal 진입점 (#224). */
public interface SharedShippingAddressGroupInternalUseCase {

    SharedShippingAddressGroupInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit);
}
