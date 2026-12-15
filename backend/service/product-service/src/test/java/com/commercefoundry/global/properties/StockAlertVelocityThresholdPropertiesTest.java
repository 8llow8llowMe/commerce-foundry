package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.global.config.StockAlertVelocityThresholdConfig;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class StockAlertVelocityThresholdPropertiesTest {

    private static final String KEY = "stock.alert.velocity-threshold.max-snapshot-age";

    @ParameterizedTest(name = "{0}")
    @CsvSource({"1m, PT1M", "6h, PT6H", "7d, PT168H"})
    @DisplayName("max-snapshot-age 는 1분 이상 7일 이하면 바인딩된다(경계 포함)")
    void bindsWithinRange(String value, Duration expected) {
        assertThat(bind(Map.of(KEY, value)).maxSnapshotAge()).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"59s", "0s", "-1h", "169h"})
    @DisplayName("범위를 벗어나면 기동하지 않는다")
    void rejectsOutOfRange(String value) {
        assertThatThrownBy(() -> bind(Map.of(KEY, value))).isInstanceOf(BindException.class);
    }

    @Test
    @DisplayName("값이 빠지면 기동하지 않는다 — 기본값은 application.yml 의 6h")
    void rejectsMissing() {
        assertThatThrownBy(() -> bind(Map.of())).isInstanceOf(BindException.class);
    }

    @Test
    @DisplayName("재주문 추천 재계산 간격보다 길어야 한다 — 같거나 짧으면 거절한다")
    void requiresLongerThanReorderFixedDelay() {
        var properties = new StockAlertVelocityThresholdProperties(Duration.ofHours(6));

        properties.requireLongerThan(Duration.ofHours(1));
        assertThatThrownBy(() -> properties.requireLongerThan(Duration.ofHours(6))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties.requireLongerThan(Duration.ofHours(24))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("기동 시 재주문 추천 재계산 간격과 함께 검증한다")
    void configValidatesAgainstReorderFixedDelay() {
        var runner = new ApplicationContextRunner().withUserConfiguration(StockAlertVelocityThresholdConfig.class).withPropertyValues(
            "stock.reorder.initial-delay=5m", "stock.reorder.stale-after=3h", "stock.reorder.sales-window-days=28",
            "stock.reorder.safety-days=7", "stock.reorder.cover-days=14", "stock.reorder.low-sample-quantity=5", KEY + "=6h");

        runner.withPropertyValues("stock.reorder.fixed-delay=1h").run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues("stock.reorder.fixed-delay=6h").run(context -> assertThat(context).hasFailed());
    }

    private static StockAlertVelocityThresholdProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
            .bindOrCreate("stock.alert.velocity-threshold", StockAlertVelocityThresholdProperties.class);
    }
}
