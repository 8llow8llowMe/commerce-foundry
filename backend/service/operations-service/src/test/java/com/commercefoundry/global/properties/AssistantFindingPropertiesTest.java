package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** 운영 비서 업무 할 일 탐지 설정 (#224 P1-3 · P2 · P3-1 PR-C · P3-2 · 고액 주문 · 같은 배송지 여러 계정 · 결제 실패 급증) — 닫힌 기본값 · yml 표기 바인딩 · 범위 밖 거절. */
class AssistantFindingPropertiesTest {

    private static final String PREFIX = "operations.assistant.findings";

    private static AssistantFindingProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate(PREFIX, AssistantFindingProperties.class);
    }

    @Test
    @DisplayName("값이 없으면 모든 게이트가 꺼지고 48시간(반품 승인 후 24시간) · 31일 · 50건 × 10쪽 · 재알림 없음이다")
    void missingValuesFallBackToClosedDefaults() {
        var properties = bind(Map.of());

        assertThat(properties.scan()).isEqualTo(new AssistantFindingProperties.Scan(false, Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(5)));
        assertThat(properties.overdueFulfillment()).isEqualTo(new AssistantFindingProperties.OverdueFulfillment(
            false, Duration.ofHours(48), Duration.ofDays(31), 50, 10, Duration.ZERO));
        assertThat(properties.overdueFulfillment().remindersEnabled()).isFalse();
        assertThat(properties.unresolvedReturn()).isEqualTo(new AssistantFindingProperties.UnresolvedReturn(
            false, Duration.ofHours(48), Duration.ofHours(24), Duration.ofDays(31), 50, 10, Duration.ZERO));
        assertThat(properties.unresolvedReturn().remindersEnabled()).isFalse();
        assertThat(properties.paymentUnknownStuck()).isEqualTo(new AssistantFindingProperties.PaymentUnknownStuck(false, Duration.ofHours(1), Duration.ofDays(90)));
        assertThat(properties.repeatedCancellation()).isEqualTo(new AssistantFindingProperties.RepeatedCancellation(false, Duration.ofDays(30), 3, Duration.ZERO));
        assertThat(properties.repeatedCancellation().remindersEnabled()).isFalse();
        assertThat(properties.highValueOrder()).isEqualTo(
            new AssistantFindingProperties.HighValueOrder(false, Duration.ofDays(31), 1_000_000L, 100_000L, Duration.ZERO));
        assertThat(properties.highValueOrder().remindersEnabled()).isFalse();
        assertThat(properties.sharedShippingAddress()).isEqualTo(new AssistantFindingProperties.SharedShippingAddress(false, Duration.ofDays(30), 3, Duration.ZERO));
        assertThat(properties.sharedShippingAddress().remindersEnabled()).isFalse();
        assertThat(properties.paymentFailureSpike()).isEqualTo(new AssistantFindingProperties.PaymentFailureSpike(false, Duration.ofHours(1), 10, 50, Duration.ZERO));
        assertThat(properties.paymentFailureSpike().remindersEnabled()).isFalse();
    }

    @Test
    @DisplayName("결제 실패 급증 키(enabled · window · min-failed-orders · min-failure-rate-percent · reminder-interval)를 그대로 읽고, 다른 종류와 섞이지 않는다 — 양 끝 경계를 받는다")
    void bindsThePaymentFailureSpikeKeys() {
        var properties = bind(Map.of(
            PREFIX + ".payment-failure-spike.enabled", "true", PREFIX + ".payment-failure-spike.window", "15m",
            PREFIX + ".payment-failure-spike.min-failed-orders", "2", PREFIX + ".payment-failure-spike.min-failure-rate-percent", "1",
            PREFIX + ".payment-failure-spike.reminder-interval", "1h"));

        assertThat(properties.paymentFailureSpike()).isEqualTo(
            new AssistantFindingProperties.PaymentFailureSpike(true, Duration.ofMinutes(15), 2, 1, Duration.ofHours(1)));
        assertThat(properties.paymentFailureSpike().remindersEnabled()).isTrue();
        assertThat(properties.paymentUnknownStuck().enabled()).isFalse();
        assertThat(properties.sharedShippingAddress().enabled()).isFalse();
        var upper = new AssistantFindingProperties.PaymentFailureSpike(true, Duration.ofHours(24), 10_000, 100, Duration.ofDays(30));
        assertThat(upper.window()).isEqualTo(Duration.ofHours(24));
        assertThat(upper.minFailedOrders()).isEqualTo(10_000);
        assertThat(upper.minFailureRatePercent()).isEqualTo(100);
    }

    @Test
    @DisplayName("같은 배송지 여러 계정 키(enabled · window · min-members · reminder-interval)를 그대로 읽고, 다른 종류와 섞이지 않는다")
    void bindsTheSharedShippingAddressKeys() {
        var properties = bind(Map.of(
            PREFIX + ".shared-shipping-address.enabled", "true", PREFIX + ".shared-shipping-address.window", "31d",
            PREFIX + ".shared-shipping-address.min-members", "3", PREFIX + ".shared-shipping-address.reminder-interval", "12h"));

        assertThat(properties.sharedShippingAddress()).isEqualTo(
            new AssistantFindingProperties.SharedShippingAddress(true, Duration.ofDays(31), 3, Duration.ofHours(12)));
        assertThat(properties.sharedShippingAddress().remindersEnabled()).isTrue();
        assertThat(properties.repeatedCancellation().enabled()).isFalse();
        assertThat(properties.highValueOrder().enabled()).isFalse();
    }

    @Test
    @DisplayName("고액 주문 키(enabled · lookback · min-krw-amount · min-usd-amount · reminder-interval)를 그대로 읽고, 다른 종류와 섞이지 않는다 — 하한은 long 이다")
    void bindsTheHighValueOrderKeys() {
        var properties = bind(Map.of(
            PREFIX + ".high-value-order.enabled", "true", PREFIX + ".high-value-order.lookback", "1d",
            PREFIX + ".high-value-order.min-krw-amount", "3000000000", PREFIX + ".high-value-order.min-usd-amount", "1",
            PREFIX + ".high-value-order.reminder-interval", "12h"));

        assertThat(properties.highValueOrder()).isEqualTo(
            new AssistantFindingProperties.HighValueOrder(true, Duration.ofDays(1), 3_000_000_000L, 1L, Duration.ofHours(12)));
        assertThat(properties.highValueOrder().remindersEnabled()).isTrue();
        assertThat(properties.overdueFulfillment().enabled()).isFalse();
        assertThat(properties.repeatedCancellation().enabled()).isFalse();
    }

    @Test
    @DisplayName("반복 취소 회원 키(enabled · window · min-orders · reminder-interval)를 그대로 읽고, 다른 종류와 섞이지 않는다 — 창은 1일~31일, 하한은 2~100 경계를 받는다")
    void bindsTheRepeatedCancellationKeys() {
        var properties = bind(Map.of(
            PREFIX + ".repeated-cancellation.enabled", "true", PREFIX + ".repeated-cancellation.window", "31d",
            PREFIX + ".repeated-cancellation.min-orders", "2", PREFIX + ".repeated-cancellation.reminder-interval", "12h"));

        assertThat(properties.repeatedCancellation()).isEqualTo(new AssistantFindingProperties.RepeatedCancellation(true, Duration.ofDays(31), 2, Duration.ofHours(12)));
        assertThat(properties.repeatedCancellation().remindersEnabled()).isTrue();
        assertThat(properties.unresolvedReturn().enabled()).isFalse();
        assertThat(properties.paymentUnknownStuck().enabled()).isFalse();
        assertThat(new AssistantFindingProperties.RepeatedCancellation(true, Duration.ofDays(1), 100, null).minOrders()).isEqualTo(100);
        assertThat(new AssistantFindingProperties.RepeatedCancellation(true, Duration.ofHours(36), null, null).window()).isEqualTo(Duration.ofHours(36));
    }

    @Test
    @DisplayName("결제 결과 미확정 키(enabled · threshold · lookback)를 그대로 읽고, 다른 종류 설정과 섞이지 않는다 — 조회 기간은 원천 상한 366일까지 받는다")
    void bindsThePaymentUnknownStuckKeys() {
        var properties = bind(Map.of(
            PREFIX + ".payment-unknown-stuck.enabled", "true", PREFIX + ".payment-unknown-stuck.threshold", "90m",
            PREFIX + ".payment-unknown-stuck.lookback", "366d"));

        assertThat(properties.paymentUnknownStuck()).isEqualTo(new AssistantFindingProperties.PaymentUnknownStuck(true, Duration.ofMinutes(90), Duration.ofDays(366)));
        assertThat(properties.overdueFulfillment().enabled()).isFalse();
        assertThat(properties.unresolvedReturn().enabled()).isFalse();
        assertThat(new AssistantFindingProperties.PaymentUnknownStuck(true, Duration.ofMinutes(59), Duration.ofHours(1)).lookback())
            .as("조회 기간이 기준 시간보다 길면 하한 1시간도 받는다").isEqualTo(Duration.ofHours(1));
        assertThatIllegalArgumentException().as("조회 기간 ≤ 기준 시간이면 수동 검토가 아닌 결제가 영영 기준에 닿지 않는다")
            .isThrownBy(() -> new AssistantFindingProperties.PaymentUnknownStuck(true, Duration.ofDays(2), Duration.ofDays(2)));
    }

    @Test
    @DisplayName("application.yml 의 키 · 기간 표기(2m · 48h · 31d · 0s)를 그대로 읽는다")
    void bindsTheDocumentedKeys() {
        var properties = bind(Map.of(
            PREFIX + ".scan.enabled", "true", PREFIX + ".scan.initial-delay", "3m", PREFIX + ".scan.fixed-delay", "15m",
            PREFIX + ".scan.lock-at-most", "4m", PREFIX + ".overdue-fulfillment.enabled", "true",
            PREFIX + ".overdue-fulfillment.threshold", "90m", PREFIX + ".overdue-fulfillment.lookback", "7d",
            PREFIX + ".overdue-fulfillment.page-size", "1", PREFIX + ".overdue-fulfillment.max-pages", "20",
            PREFIX + ".overdue-fulfillment.reminder-interval", "6h"));

        assertThat(properties.scan()).isEqualTo(new AssistantFindingProperties.Scan(true, Duration.ofMinutes(3), Duration.ofMinutes(15), Duration.ofMinutes(4)));
        assertThat(properties.overdueFulfillment()).isEqualTo(new AssistantFindingProperties.OverdueFulfillment(
            true, Duration.ofMinutes(90), Duration.ofDays(7), 1, 20, Duration.ofHours(6)));
        assertThat(properties.overdueFulfillment().remindersEnabled()).isTrue();
    }

    @Test
    @DisplayName("미처리 반품 키(requested-threshold · pending-threshold 등)를 그대로 읽고, 미출고 설정과 섞이지 않는다")
    void bindsTheUnresolvedReturnKeys() {
        var properties = bind(Map.of(
            PREFIX + ".unresolved-return.enabled", "true", PREFIX + ".unresolved-return.requested-threshold", "72h",
            PREFIX + ".unresolved-return.pending-threshold", "90m", PREFIX + ".unresolved-return.lookback", "14d",
            PREFIX + ".unresolved-return.page-size", "1", PREFIX + ".unresolved-return.max-pages", "20",
            PREFIX + ".unresolved-return.reminder-interval", "12h"));

        assertThat(properties.unresolvedReturn()).isEqualTo(new AssistantFindingProperties.UnresolvedReturn(
            true, Duration.ofHours(72), Duration.ofMinutes(90), Duration.ofDays(14), 1, 20, Duration.ofHours(12)));
        assertThat(properties.unresolvedReturn().remindersEnabled()).isTrue();
        assertThat(properties.overdueFulfillment().enabled()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "scan.initial-delay, 0s", "scan.fixed-delay, 2d", "scan.lock-at-most, 31m",
        "overdue-fulfillment.threshold, 30s", "overdue-fulfillment.threshold, 61s", "overdue-fulfillment.threshold, 31d",
        "overdue-fulfillment.lookback, 59m", "overdue-fulfillment.lookback, 32d",
        "overdue-fulfillment.page-size, 0", "overdue-fulfillment.page-size, 51", "overdue-fulfillment.max-pages, 0", "overdue-fulfillment.max-pages, 21",
        "overdue-fulfillment.reminder-interval, 30s", "overdue-fulfillment.reminder-interval, 31d",
        "unresolved-return.requested-threshold, 30s", "unresolved-return.requested-threshold, 61s", "unresolved-return.requested-threshold, 31d",
        "unresolved-return.pending-threshold, 30s", "unresolved-return.pending-threshold, 61s", "unresolved-return.pending-threshold, 31d",
        "unresolved-return.lookback, 59m", "unresolved-return.lookback, 32d", "unresolved-return.lookback, 48h", "unresolved-return.lookback, 2h",
        "unresolved-return.page-size, 0", "unresolved-return.page-size, 51", "unresolved-return.max-pages, 0", "unresolved-return.max-pages, 21",
        "unresolved-return.reminder-interval, 30s", "unresolved-return.reminder-interval, 31d",
        "payment-unknown-stuck.threshold, 59s", "payment-unknown-stuck.threshold, 31d",
        "payment-unknown-stuck.lookback, 59m", "payment-unknown-stuck.lookback, 367d", "payment-unknown-stuck.lookback, 1h",
        "repeated-cancellation.window, 23h", "repeated-cancellation.window, 32d", "repeated-cancellation.window, 86401s",
        "repeated-cancellation.min-orders, 1", "repeated-cancellation.min-orders, 101",
        "repeated-cancellation.reminder-interval, 30s", "repeated-cancellation.reminder-interval, 31d",
        "high-value-order.lookback, 23h", "high-value-order.lookback, 32d", "high-value-order.lookback, 86401s",
        "high-value-order.min-krw-amount, 0", "high-value-order.min-krw-amount, -1", "high-value-order.min-usd-amount, 0", "high-value-order.min-usd-amount, -1",
        "high-value-order.reminder-interval, 30s", "high-value-order.reminder-interval, 31d",
        "shared-shipping-address.window, 23h", "shared-shipping-address.window, 32d", "shared-shipping-address.window, 86401s",
        "shared-shipping-address.min-members, 2", "shared-shipping-address.min-members, 101",
        "shared-shipping-address.reminder-interval, 30s", "shared-shipping-address.reminder-interval, 31d",
        "payment-failure-spike.window, 14m", "payment-failure-spike.window, 1441m", "payment-failure-spike.window, 3601s",
        "payment-failure-spike.min-failed-orders, 1", "payment-failure-spike.min-failed-orders, 10001",
        "payment-failure-spike.min-failure-rate-percent, 0", "payment-failure-spike.min-failure-rate-percent, 101",
        "payment-failure-spike.reminder-interval, 30s", "payment-failure-spike.reminder-interval, 31d"
    })
    @DisplayName("범위 밖이면 기동하지 않는다 — 한 스캔 원천은 1,000건(쪽 크기 × 쪽 수) 이하다")
    void outOfRangeValuesStopTheStartup(String key, String value) {
        assertThatThrownBy(() -> bind(Map.of(PREFIX + "." + key, value))).rootCause().isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theScanSizeLimitKeepsTheWriteTransactionSmall() {
        assertThat(AssistantFindingProperties.MAX_ITEMS_PER_SCAN).isEqualTo(1_000);
        assertThatIllegalArgumentException().isThrownBy(() -> new AssistantFindingProperties.OverdueFulfillment(true, null, null, 50, 21, null));
        assertThat(new AssistantFindingProperties.OverdueFulfillment(true, null, null, 50, 20, null).maxPages()).isEqualTo(20);
        assertThatIllegalArgumentException().isThrownBy(() -> new AssistantFindingProperties.UnresolvedReturn(true, null, null, null, 50, 21, null));
        assertThat(new AssistantFindingProperties.UnresolvedReturn(true, null, null, null, 50, 20, null).maxPages()).isEqualTo(20);
    }
}
