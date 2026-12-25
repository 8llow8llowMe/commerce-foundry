package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;
import java.util.List;

/** 대표 주문 아이디 오름차순의 같은 배송지 묶음과 반환 상한 초과 여부 (#224). 배송지 · 회원 아이디는 애플리케이션으로 올리지 않는다. */
public record SharedShippingAddressGroupInfo(List<Group> groups, boolean truncated) {

    public SharedShippingAddressGroupInfo {
        groups = List.copyOf(groups);
    }

    /**
     * @param representativeOrderId 범위 안 그 묶음의 가장 작은 주문 아이디
     * @param memberCount 범위 안 그 묶음의 서로 다른 회원 수
     * @param lastOrderedAt 범위 안 그 묶음의 가장 늦은 주문 생성 시각
     */
    public record Group(long representativeOrderId, long memberCount, Instant lastOrderedAt) {
    }
}
