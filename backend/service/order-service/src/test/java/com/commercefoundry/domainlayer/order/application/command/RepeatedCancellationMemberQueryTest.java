package com.commercefoundry.domainlayer.order.application.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 반복 취소 회원 조회 입력 경계 (#224) — 시각 범위는 미처리 반품 조회와 같은 규칙이고, 하한 2~100 · 커서 0 이상 · 상한 1~50 이다. */
class RepeatedCancellationMemberQueryTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    private static final Instant CUTOFF = FROM.plus(Duration.ofDays(31));

    @Test
    void acceptsTheInclusiveBoundariesOfEveryArgument() {
        assertThat(new RepeatedCancellationMemberQuery(Instant.EPOCH, Instant.EPOCH.plus(1, ChronoUnit.MICROS), 2, 0, 1)).isNotNull();
        assertThat(new RepeatedCancellationMemberQuery(FROM, CUTOFF, 100, Long.MAX_VALUE, 50)).isNotNull();
    }

    @Test
    void rejectsInvalidTimeWindows() {
        assertThatIllegalArgumentException().isThrownBy(() -> query(null, CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> query(FROM, null));
        assertThatIllegalArgumentException().isThrownBy(() -> query(Instant.EPOCH.minus(1, ChronoUnit.MICROS), Instant.EPOCH.plusSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> query(FROM.plusNanos(1), CUTOFF));
        assertThatIllegalArgumentException().isThrownBy(() -> query(FROM, CUTOFF.minusNanos(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> query(FROM, FROM));
        assertThatIllegalArgumentException().isThrownBy(() -> query(CUTOFF, FROM));
        assertThatIllegalArgumentException().isThrownBy(() -> query(FROM, CUTOFF.plus(1, ChronoUnit.MICROS)));
    }

    @ParameterizedTest
    @ValueSource(ints = {Integer.MIN_VALUE, 0, 1, 101, Integer.MAX_VALUE})
    void rejectsMinOrdersOutsideTwoToHundred(int minOrders) {
        assertThatIllegalArgumentException().isThrownBy(() -> new RepeatedCancellationMemberQuery(FROM, CUTOFF, minOrders, 0, 10));
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 100})
    void acceptsMinOrdersBoundaries(int minOrders) {
        assertThat(new RepeatedCancellationMemberQuery(FROM, CUTOFF, minOrders, 0, 10).minOrders()).isEqualTo(minOrders);
    }

    @Test
    void rejectsNegativeCursor() {
        assertThatIllegalArgumentException().isThrownBy(() -> new RepeatedCancellationMemberQuery(FROM, CUTOFF, 2, -1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new RepeatedCancellationMemberQuery(FROM, CUTOFF, 2, Long.MIN_VALUE, 10));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 51})
    void rejectsLimitOutsideOneToFifty(int limit) {
        assertThatIllegalArgumentException().isThrownBy(() -> new RepeatedCancellationMemberQuery(FROM, CUTOFF, 2, 0, limit));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 50})
    void acceptsLimitBoundaries(int limit) {
        assertThat(new RepeatedCancellationMemberQuery(FROM, CUTOFF, 2, 0, limit).limit()).isEqualTo(limit);
    }

    private static RepeatedCancellationMemberQuery query(Instant from, Instant cutoff) {
        return new RepeatedCancellationMemberQuery(from, cutoff, 2, 0, 10);
    }
}
