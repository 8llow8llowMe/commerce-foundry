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

/** 운영 비서 업무 할 일 탐지 설정 (#224 P1-3) — 닫힌 기본값 · yml 표기 바인딩 · 범위 밖 거절. */
class AssistantFindingPropertiesTest {

    private static final String PREFIX = "operations.assistant.findings";

    private static AssistantFindingProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate(PREFIX, AssistantFindingProperties.class);
    }

    @Test
    @DisplayName("값이 없으면 두 게이트 모두 꺼지고 48시간 · 31일 · 50건 × 10쪽 · 재알림 없음이다")
    void missingValuesFallBackToClosedDefaults() {
        var properties = bind(Map.of());

        assertThat(properties.scan()).isEqualTo(new AssistantFindingProperties.Scan(false, Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(5)));
        assertThat(properties.overdueFulfillment()).isEqualTo(new AssistantFindingProperties.OverdueFulfillment(
            false, Duration.ofHours(48), Duration.ofDays(31), 50, 10, Duration.ZERO));
        assertThat(properties.overdueFulfillment().remindersEnabled()).isFalse();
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

    @ParameterizedTest
    @CsvSource({
        "scan.initial-delay, 0s", "scan.fixed-delay, 2d", "scan.lock-at-most, 31m",
        "overdue-fulfillment.threshold, 30s", "overdue-fulfillment.threshold, 61s", "overdue-fulfillment.threshold, 31d",
        "overdue-fulfillment.lookback, 59m", "overdue-fulfillment.lookback, 32d",
        "overdue-fulfillment.page-size, 0", "overdue-fulfillment.page-size, 51", "overdue-fulfillment.max-pages, 0", "overdue-fulfillment.max-pages, 21",
        "overdue-fulfillment.reminder-interval, 30s", "overdue-fulfillment.reminder-interval, 31d"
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
    }
}
