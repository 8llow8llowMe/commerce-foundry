package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    private static StockAlertVelocityThresholdProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties))
            .bindOrCreate("stock.alert.velocity-threshold", StockAlertVelocityThresholdProperties.class);
    }
}
