package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.util.List;
import java.util.Objects;

/**
 * order 원천 {@code shared-shipping-address-groups} 한 쪽 (#224).
 *
 * <p>원천은 대표 주문 아이디 오름차순 keyset 이다. 다음 쪽은 이 쪽 마지막 대표 주문 아이디를 {@code afterOrderId} 로 넘겨 읽는다.
 *
 * @param groups 원천 순서 그대로의 묶음(대표 주문 아이디 엄격한 오름차순)
 * @param truncated 이 쪽 뒤에 묶음이 더 있는지
 */
public record SharedShippingAddressGroupPage(List<SharedShippingAddressGroup> groups, boolean truncated) {

    public SharedShippingAddressGroupPage {
        groups = List.copyOf(Objects.requireNonNull(groups, "groups"));
        if (truncated && groups.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
        for (int index = 1; index < groups.size(); index++) {
            if (groups.get(index).representativeOrderId() <= groups.get(index - 1).representativeOrderId()) {
                throw new IllegalArgumentException("groups");
            }
        }
    }
}
