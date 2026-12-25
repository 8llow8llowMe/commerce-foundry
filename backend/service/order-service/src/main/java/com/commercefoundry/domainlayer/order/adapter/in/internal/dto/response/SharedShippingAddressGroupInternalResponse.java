package com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response;

import java.time.Instant;
import java.util.List;

/** 같은 배송지 묶음. 대표 주문 아이디(문자열) · 서로 다른 회원 수 · 마지막 주문 시각만 싣는다 — 배송지 · 받는 분 · 회원 아이디와 그 해시 · 파생값 없음 (#224). */
public record SharedShippingAddressGroupInternalResponse(List<Group> groups, boolean truncated) {

    public record Group(String representativeOrderId, long memberCount, Instant lastOrderedAt) {
    }
}
