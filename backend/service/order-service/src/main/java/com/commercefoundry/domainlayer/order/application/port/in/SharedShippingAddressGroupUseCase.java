package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo;

/** 주문 생성 시각 범위의 결제된 주문에서 서로 다른 회원이 하한 이상 쓴 배송지 묶음을 읽는다. */
public interface SharedShippingAddressGroupUseCase {

    SharedShippingAddressGroupInfo read(SharedShippingAddressGroupQuery query);
}
