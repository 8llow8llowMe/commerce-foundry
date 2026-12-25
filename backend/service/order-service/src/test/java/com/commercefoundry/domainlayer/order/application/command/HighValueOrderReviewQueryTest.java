package com.commercefoundry.domainlayer.order.application.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 고액 주문 검토 후보 조회 입력 경계 (#224) — 시각 범위는 다른 검토 후보 조회와 같은 규칙이고, 통화별 하한 1 이상 · 커서 0 이상 · 상한 1~50 이다. */
class HighValueOrderReviewQueryTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.123456Z");
    private static final Instant CUTOFF = FROM.plus(Duration.ofDays(31));

    @Test
    void acceptsTheInclusiveBoundariesOfEveryArgument() {
        assertThat(new HighValueOrderReviewQuery(Instant.EPOCH, Instant.EPOCH.plus(1, ChronoUnit.MICROS), 1, 1, 0, 1)).isNotNull();
        assertThat(new HighValueOrderReviewQuery(FROM, CUTOFF, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, 50)).isNotNull();
    }

    /** 하한은 통화마다 하나다. 통화가 늘면 그 통화의 고액 주문이 조용히 빠지므로 여기서 먼저 깨지게 한다 — 질의 · 원천 계약 · 설정에 하한을 함께 더한다. */
    @Test
    void everySupportedCurrencyHasItsOwnMinimumAmount() {
        assertThat(CurrencyCode.values()).containsExactlyInAnyOrder(CurrencyCode.KRW, CurrencyCode.USD);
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
    @ValueSource(longs = {Long.MIN_VALUE, -1, 0})
    void rejectsMinimumAmountsBelowOneInEitherCurrency(long amount) {
        assertThatIllegalArgumentException().isThrownBy(() -> new HighValueOrderReviewQuery(FROM, CUTOFF, amount, 1, 0, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new HighValueOrderReviewQuery(FROM, CUTOFF, 1, amount, 0, 10));
    }

    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1})
    void rejectsNegativeCursor(long afterOrderId) {
        assertThatIllegalArgumentException().isThrownBy(() -> new HighValueOrderReviewQuery(FROM, CUTOFF, 1, 1, afterOrderId, 10));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 51})
    void rejectsLimitOutsideOneToFifty(int limit) {
        assertThatIllegalArgumentException().isThrownBy(() -> new HighValueOrderReviewQuery(FROM, CUTOFF, 1, 1, 0, limit));
    }

    private static HighValueOrderReviewQuery query(Instant from, Instant cutoff) {
        return new HighValueOrderReviewQuery(from, cutoff, 1, 1, 0, 10);
    }
}
