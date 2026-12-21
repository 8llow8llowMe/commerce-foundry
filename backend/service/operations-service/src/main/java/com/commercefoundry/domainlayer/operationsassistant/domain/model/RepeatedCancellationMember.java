package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * order 원천이 반복 취소 회원으로 준 회원 한 명 (#224 P3-2, order {@code repeated-cancellation-members}). 판정은 하지 않은 원천 사실이다 —
 * 원천이 요청 하한({@code minOrders}) 이상인 회원만 주므로 이 행이 곧 탐지 항목 후보다.
 *
 * <p><b>회원 아이디는 로그 · 알림 · 예외 메시지에 싣지 않는다</b> — 그래서 {@link #toString()} 도 아이디를 내지 않는다.
 *
 * @param memberId 회원 아이디(양수)
 * @param canceledOrderCount 범위 안에서 결제 후 취소를 <b>접수</b>한 서로 다른 주문 수(거절 · 진행 중 포함 — 취소 완료 수가 아니다)
 * @param lastRequestedAt 그 회원의 범위 안 취소 클레임 접수 시각의 최댓값(마이크로초 정밀도)
 */
public record RepeatedCancellationMember(long memberId, long canceledOrderCount, Instant lastRequestedAt) {

    public RepeatedCancellationMember {
        if (memberId <= 0) {
            throw new IllegalArgumentException("memberId");
        }
        if (canceledOrderCount < 1) {
            throw new IllegalArgumentException("canceledOrderCount");
        }
        Objects.requireNonNull(lastRequestedAt, "lastRequestedAt");
    }

    /** 회원 아이디를 내지 않는다 — 실수로 로그 · 단언 메시지에 찍혀도 새지 않게. */
    @Override
    public String toString() {
        return "RepeatedCancellationMember[canceledOrderCount=" + canceledOrderCount + ", lastRequestedAt=" + lastRequestedAt + "]";
    }
}
