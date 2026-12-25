package com.commercefoundry.domainlayer.operationsassistant.application.port.out;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import java.time.Instant;

/**
 * order 의 같은 배송지 묶음 한 쪽 (#224, {@code GET /internal/v1/orders/shared-shipping-address-groups}). 읽기 전용이다.
 * 범위는 주문 생성 시각 {@code [fromInclusive, cutoffExclusive)} 이고, 결제된 주문의 배송지 하나를 서로 다른 회원 {@code minMembers} 명 이상이 쓴 묶음을
 * {@code afterOrderId} 뒤부터 대표 주문 아이디 오름차순으로 최대 {@code limit} 묶음이다. 배송지 · 회원 아이디는 받지 않는다.
 *
 * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException 원천 실패 · 서킷 열림 · 계약 위반
 */
public interface SharedShippingAddressSourcePort {

    SharedShippingAddressGroupPage readGroups(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit);
}
