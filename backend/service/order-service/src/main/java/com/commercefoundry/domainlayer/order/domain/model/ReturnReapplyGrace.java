package com.commercefoundry.domainlayer.order.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 반품 정리 뒤 재접수 유예 (#722) — 반품 정리(거절 · 일부 환불)로 배송 완료에 돌아온 주문의 자동 구매 확정 기한을 정한다.
 *
 * <pre>
 * 기한 = max(배송 완료 + P, min(정리 시각 + N, 배송 완료 + M))
 * </pre>
 *
 * <ul>
 *   <li>P({@code confirmationPeriod}) — 기본 구매 확정 기간. 기한은 이보다 앞당겨지지 않는다(일찍 거절해도 배송 완료 + P)</li>
 *   <li>N({@code grace}) — 정리 뒤 고객이 다시 반품을 접수할 수 있게 자동 확정을 미루는 기간</li>
 *   <li>M({@code cap}) — 배송 완료 시각 기준 절대 상한. 반복 거절로 기한이 끝없이 늘지 않는다</li>
 * </ul>
 *
 * <p>자동 확정만 미룬다 — 고객 직접 구매 확정 · 신규 반품 접수 조건은 이 값을 보지 않는다.
 *
 * @param confirmationPeriod 기본 구매 확정 기간 P (양수)
 * @param grace 정리 뒤 유예 N (양수)
 * @param cap 배송 완료 기준 절대 상한 M — P 이상
 */
public record ReturnReapplyGrace(Duration confirmationPeriod, Duration grace, Duration cap) {

    public ReturnReapplyGrace {
        Objects.requireNonNull(confirmationPeriod, "confirmationPeriod");
        Objects.requireNonNull(grace, "grace");
        Objects.requireNonNull(cap, "cap");
        if (!confirmationPeriod.isPositive() || !grace.isPositive() || !cap.isPositive()) {
            throw new IllegalArgumentException("구매 확정 기간 · 재접수 유예 · 상한은 양수여야 합니다");
        }
        if (cap.compareTo(confirmationPeriod) < 0) {
            throw new IllegalArgumentException("재접수 유예 상한은 기본 구매 확정 기간 이상이어야 합니다: cap=" + cap + ", period=" + confirmationPeriod);
        }
    }

    /**
     * 자동 구매 확정 기한 — 위 산식을 DB 정밀도(마이크로초)로 자른다. 결과는 늘 {@code deliveredAt + P} 이상 {@code deliveredAt + M} 이하다.
     *
     * @param deliveredAt 보존된 배송 완료 시각
     * @param settledAt 반품 정리(배송 완료 복귀) 시각
     */
    public Instant dueAt(Instant deliveredAt, Instant settledAt) {
        Objects.requireNonNull(deliveredAt, "deliveredAt");
        Objects.requireNonNull(settledAt, "settledAt");
        Instant defaultDue = deliveredAt.plus(confirmationPeriod);
        Instant capped = min(settledAt.plus(grace), deliveredAt.plus(cap));
        return (capped.isAfter(defaultDue) ? capped : defaultDue).truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant min(Instant left, Instant right) {
        return left.isAfter(right) ? right : left;
    }
}
