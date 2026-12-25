package com.commercefoundry.domainlayer.order.application.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 같은 배송지 묶음 조회 입력 경계 (#224) — 시각 범위는 다른 검토 후보 조회와 같은 규칙이고, 회원 수 하한 3~100 · 커서 0 이상 · 상한 1~500 이다. */
class SharedShippingAddressGroupQueryTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    private static final Instant CUTOFF = FROM.plus(Duration.ofDays(31));

    @Test
    void acceptsTheInclusiveBoundariesOfEveryArgument() {
        assertThat(new SharedShippingAddressGroupQuery(Instant.EPOCH, Instant.EPOCH.plus(1, ChronoUnit.MICROS), 3, 0, 1)).isNotNull();
        assertThat(new SharedShippingAddressGroupQuery(FROM, CUTOFF, 100, Long.MAX_VALUE, 50)).isNotNull();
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
    @ValueSource(ints = {Integer.MIN_VALUE, 0, 1, 2, 101, Integer.MAX_VALUE})
    void rejectsMinMembersOutsideThreeToHundred(int minMembers) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedShippingAddressGroupQuery(FROM, CUTOFF, minMembers, 0, 10));
    }

    @ParameterizedTest
    @ValueSource(ints = {3, 100})
    void acceptsMinMembersBoundaries(int minMembers) {
        assertThat(new SharedShippingAddressGroupQuery(FROM, CUTOFF, minMembers, 0, 10).minMembers()).isEqualTo(minMembers);
    }

    @Test
    void rejectsNegativeCursor() {
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedShippingAddressGroupQuery(FROM, CUTOFF, 3, -1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedShippingAddressGroupQuery(FROM, CUTOFF, 3, Long.MIN_VALUE, 10));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 501})
    void rejectsLimitOutsideOneToFiveHundred(int limit) {
        assertThatIllegalArgumentException().isThrownBy(() -> new SharedShippingAddressGroupQuery(FROM, CUTOFF, 3, 0, limit));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 500})
    void acceptsLimitBoundaries(int limit) {
        assertThat(new SharedShippingAddressGroupQuery(FROM, CUTOFF, 3, 0, limit).limit()).isEqualTo(limit);
    }

    private static SharedShippingAddressGroupQuery query(Instant from, Instant cutoff) {
        return new SharedShippingAddressGroupQuery(from, cutoff, 3, 0, 10);
    }
}
