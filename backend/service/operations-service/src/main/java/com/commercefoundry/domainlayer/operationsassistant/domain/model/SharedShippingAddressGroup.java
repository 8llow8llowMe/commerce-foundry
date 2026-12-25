package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * order 원천이 준 같은 배송지 묶음 하나 (#224, order {@code shared-shipping-address-groups}). 부정 거래 판정이 아닌 원천 사실이다 —
 * 원천이 요청 하한({@code minMembers}) 이상인 묶음만 주므로 이 행이 곧 탐지 항목 후보다. 배송지 · 받는 분 · 회원 아이디는 원천이 주지 않는다.
 *
 * <p><b>대표 주문 아이디는 로그 · 알림 · 예외 메시지에 싣지 않는다</b> — 그래서 {@link #toString()} 도 아이디를 내지 않는다.
 *
 * @param representativeOrderId 대표 주문 아이디(양수) — 범위 안 그 묶음의 가장 작은 주문 아이디
 * @param memberCount 범위 안에서 그 배송지로 주문한 서로 다른 회원 수(주문 수가 아니다)
 * @param lastOrderedAt 그 묶음의 범위 안 주문 생성 시각의 최댓값(마이크로초 정밀도)
 */
public record SharedShippingAddressGroup(long representativeOrderId, long memberCount, Instant lastOrderedAt) {

    public SharedShippingAddressGroup {
        if (representativeOrderId <= 0) {
            throw new IllegalArgumentException("representativeOrderId");
        }
        if (memberCount < 1) {
            throw new IllegalArgumentException("memberCount");
        }
        Objects.requireNonNull(lastOrderedAt, "lastOrderedAt");
    }

    /** 대표 주문 아이디를 내지 않는다 — 실수로 로그 · 단언 메시지에 찍혀도 새지 않게. */
    @Override
    public String toString() {
        return "SharedShippingAddressGroup[memberCount=" + memberCount + ", lastOrderedAt=" + lastOrderedAt + "]";
    }
}
