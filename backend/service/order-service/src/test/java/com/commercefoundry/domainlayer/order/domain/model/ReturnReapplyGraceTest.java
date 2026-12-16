package com.commercefoundry.domainlayer.order.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 재접수 유예 기한 산식 (#722) — {@code max(D + P, min(S + N, D + M))}, 마이크로초 자름, 설정 불변식. */
class ReturnReapplyGraceTest {
    private static final Instant DELIVERED_AT = Instant.parse("2026-11-01T00:00:00Z");
    private static final ReturnReapplyGrace GRACE = new ReturnReapplyGrace(Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(37));

    @ParameterizedTest(name = "정리 {0}일째 → 기한 {1}일째")
    @CsvSource({
        // 정리가 배송 완료 직후면 기본 기한(P)이 이긴다 — 유예가 확정을 앞당기지 않는다
        "-1, 7", "0, 7",
        // 그 사이는 정리 + N
        "1, 8", "10, 17", "29, 36",
        // 정리 + N 이 상한(M)에 닿으면 상한에서 멈춘다
        "30, 37", "31, 37", "100, 37"
    })
    @DisplayName("기한 = max(배송 완료 + P, min(정리 + N, 배송 완료 + M))")
    void dueFollowsFormula(long settledDay, long dueDay) {
        Instant settledAt = DELIVERED_AT.plus(Duration.ofDays(settledDay));

        assertThat(GRACE.dueAt(DELIVERED_AT, settledAt)).isEqualTo(DELIVERED_AT.plus(Duration.ofDays(dueDay)));
    }

    @Test
    @DisplayName("기한은 DB 정밀도(마이크로초)로 자른다")
    void dueIsTruncatedToMicroseconds() {
        Instant settledAt = DELIVERED_AT.plus(Duration.ofDays(10)).plusNanos(123_456_789);

        assertThat(GRACE.dueAt(DELIVERED_AT, settledAt)).isEqualTo(DELIVERED_AT.plus(Duration.ofDays(17)).plusNanos(123_456_000));
    }

    @Test
    @DisplayName("기간이 0 이하이거나 상한이 기본 기간보다 짧으면 만들지 않는다 — 상한 = 기본 기간이면 기한은 늘 기본 기한이다")
    void invariants() {
        assertThatThrownBy(() -> new ReturnReapplyGrace(Duration.ZERO, Duration.ofDays(7), Duration.ofDays(37))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReturnReapplyGrace(Duration.ofDays(7), Duration.ZERO, Duration.ofDays(37))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReturnReapplyGrace(Duration.ofDays(7), Duration.ofDays(-1), Duration.ofDays(37)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReturnReapplyGrace(Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(6))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReturnReapplyGrace(null, Duration.ofDays(7), Duration.ofDays(37))).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> GRACE.dueAt(null, DELIVERED_AT)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> GRACE.dueAt(DELIVERED_AT, null)).isInstanceOf(NullPointerException.class);

        ReturnReapplyGrace noExtension = new ReturnReapplyGrace(Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(7));
        assertThat(noExtension.dueAt(DELIVERED_AT, DELIVERED_AT.plus(Duration.ofDays(20)))).isEqualTo(DELIVERED_AT.plus(Duration.ofDays(7)));
    }
}
