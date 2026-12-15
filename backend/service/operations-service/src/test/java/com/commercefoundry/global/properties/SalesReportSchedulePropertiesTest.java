package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class SalesReportSchedulePropertiesTest {

    private static final String PREFIX = "operations.sales-report.schedule";

    @Test
    @DisplayName("값이 없으면 기본 OFF · 1분 주기 · 07:00 / 07:30 / 08:00 이다")
    void bindsDefaults() {
        SalesReportScheduleProperties properties = bind(Map.of());

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.initialDelay()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.fixedDelay()).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.dailyAt()).isEqualTo(LocalTime.of(7, 0));
        assertThat(properties.weeklyAt()).isEqualTo(LocalTime.of(7, 30));
        assertThat(properties.monthlyAt()).isEqualTo(LocalTime.of(8, 0));
    }

    @Test
    @DisplayName("설정한 값으로 바인딩한다")
    void bindsConfiguredValues() {
        SalesReportScheduleProperties properties = bind(Map.of(
            PREFIX + ".enabled", "true",
            PREFIX + ".initial-delay", "0s",
            PREFIX + ".fixed-delay", "30s",
            PREFIX + ".daily-at", "06:30",
            PREFIX + ".weekly-at", "09:00",
            PREFIX + ".monthly-at", "10:15"
        ));

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.initialDelay()).isZero();
        assertThat(properties.fixedDelay()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.dailyAt()).isEqualTo(LocalTime.of(6, 30));
        assertThat(properties.weeklyAt()).isEqualTo(LocalTime.of(9, 0));
        assertThat(properties.monthlyAt()).isEqualTo(LocalTime.of(10, 15));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0s", "-1m"})
    @DisplayName("fixed-delay 가 0 이하면 기동하지 않는다")
    void rejectsNonPositiveFixedDelay(String fixedDelay) {
        assertThatThrownBy(() -> bind(Map.of(PREFIX + ".fixed-delay", fixedDelay)))
            .isInstanceOf(BindException.class)
            .rootCause()
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("fixed-delay");
    }

    @Test
    @DisplayName("initial-delay 가 음수면 기동하지 않는다")
    void rejectsNegativeInitialDelay() {
        assertThatThrownBy(() -> bind(Map.of(PREFIX + ".initial-delay", "-1s")))
            .isInstanceOf(BindException.class)
            .rootCause()
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("initial-delay");
    }

    private static SalesReportScheduleProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate(PREFIX, SalesReportScheduleProperties.class);
    }
}
