package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * order 원천이 고액 주문 검토 후보로 준 주문 한 건 (#224, order {@code high-value-review-candidates}). 원천이 통화별 하한 이상인 출고 전 주문만 주므로
 * 이 행이 곧 탐지 항목이다. 금액 · 통화는 원천이 주지 않는다.
 *
 * <p><b>주문 아이디는 로그 · 알림 · 예외 메시지에 싣지 않는다</b> — 그래서 {@link #toString()} 도 아이디를 내지 않는다.
 *
 * @param orderId 주문 아이디(양수)
 * @param orderedAt 주문 생성 시각(마이크로초 정밀도)
 */
public record HighValueOrderCandidate(long orderId, Instant orderedAt) {

    public HighValueOrderCandidate {
        if (orderId <= 0) {
            throw new IllegalArgumentException("orderId");
        }
        Objects.requireNonNull(orderedAt, "orderedAt");
    }

    /** 주문 아이디를 내지 않는다 — 실수로 로그 · 단언 메시지에 찍혀도 새지 않게. */
    @Override
    public String toString() {
        return "HighValueOrderCandidate[orderedAt=" + orderedAt + "]";
    }
}
