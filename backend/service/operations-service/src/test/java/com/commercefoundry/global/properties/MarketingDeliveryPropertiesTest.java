package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** 회원별 발송 빈도 제한 설정 (#230) — 기본 OFF, 하나만 있거나 범위 밖이면 기동하지 않는다. */
class MarketingDeliveryPropertiesTest {

    private static final String PREFIX = "operations.marketing-delivery";
    private static final String MAX_COUNT = PREFIX + ".frequency-cap.max-count";
    private static final String WINDOW = PREFIX + ".frequency-cap.window";

    @Test
    @DisplayName("빈도 제한 키가 없으면 꺼진다 — 값 객체는 비어 있지 않다")
    void frequencyCapIsOffWithoutKeys() {
        MarketingDeliveryProperties properties = bind(Map.of());

        assertThat(properties.frequencyCap().enabled()).isFalse();
        assertThat(properties.frequencyCap().maxCount()).isNull();
        assertThat(properties.frequencyCap().window()).isNull();
    }

    @Test
    @DisplayName("두 키가 빈 문자열이면(application.yml 기본값) 꺼진다")
    void emptyStringsBindAsOff() {
        assertThat(bind(Map.of(MAX_COUNT, "", WINDOW, "")).frequencyCap().enabled()).isFalse();
    }

    @Test
    @DisplayName("application.yml 과 같은 빈 기본값 플레이스홀더를 환경변수 없이 해석하면 컨텍스트가 뜨고 꺼진다")
    void emptyPlaceholderDefaultsStartContextWithCapOff() {
        new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class)
            .withPropertyValues(
                PREFIX + ".zone=Asia/Seoul",
                MAX_COUNT + "=${MARKETING_FREQUENCY_CAP_MAX_COUNT_TEST_UNSET:}",
                WINDOW + "=${MARKETING_FREQUENCY_CAP_WINDOW_TEST_UNSET:}")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(MarketingDeliveryProperties.class).frequencyCap().enabled()).isFalse();
            });
    }

    @ParameterizedTest(name = "max-count={0}, window={1}")
    @CsvSource({"3, P7D, 3, PT168H", "1, PT1H, 1, PT1H", "100, P90D, 100, PT2160H", "5, 7d, 5, PT168H"})
    @DisplayName("두 값이 함께 있고 범위(1~100 · PT1H~P90D, 경계 포함) 안이면 켜진다")
    void bindsBothValues(String maxCount, String window, int expectedCount, Duration expectedWindow) {
        MarketingDeliveryProperties.FrequencyCap cap = bind(Map.of(MAX_COUNT, maxCount, WINDOW, window)).frequencyCap();

        assertThat(cap.enabled()).isTrue();
        assertThat(cap.maxCount()).isEqualTo(expectedCount);
        assertThat(cap.window()).isEqualTo(expectedWindow);
    }

    @ParameterizedTest(name = "max-count=''{0}'', window=''{1}''")
    @CsvSource({"3,", ",P7D", "3,<none>", "<none>,P7D"})
    @DisplayName("한 값만 있으면 두 키 이름을 담은 오류로 기동하지 않는다")
    void rejectsOnlyOneValue(String maxCount, String window) {
        Map<String, String> values = new HashMap<>();
        if (!"<none>".equals(maxCount)) {
            values.put(MAX_COUNT, maxCount == null ? "" : maxCount);
        }
        if (!"<none>".equals(window)) {
            values.put(WINDOW, window == null ? "" : window);
        }

        assertThatThrownBy(() -> bind(values)).isInstanceOf(BindException.class)
            .rootCause().isInstanceOf(IllegalArgumentException.class).hasMessageContaining(MAX_COUNT).hasMessageContaining(WINDOW);
    }

    @ParameterizedTest(name = "max-count={0}, window={1}")
    @CsvSource({"0, P7D, max-count", "101, P7D, max-count", "-1, P7D, max-count", "3, PT59M59S, window", "3, P90DT1S, window", "3, P91D, window"})
    @DisplayName("상한 1~100 · 기간 PT1H~P90D 밖이면 그 키 이름을 담은 오류로 기동하지 않는다")
    void rejectsOutOfRange(String maxCount, String window, String key) {
        assertThatThrownBy(() -> bind(Map.of(MAX_COUNT, maxCount, WINDOW, window))).isInstanceOf(BindException.class)
            .rootCause().isInstanceOf(IllegalArgumentException.class).hasMessageContaining("frequency-cap." + key);
    }

    @Test
    @DisplayName("생성자로 만들 때 빈도 제한이 null 이면 꺼짐으로 채운다")
    void nullFrequencyCapIsOff() {
        assertThat(new MarketingDeliveryProperties(true, java.time.ZoneId.of("Asia/Seoul"), null, null, null).frequencyCap().enabled()).isFalse();
    }

    private static MarketingDeliveryProperties bind(Map<String, String> frequencyCap) {
        Map<String, String> values = new HashMap<>(frequencyCap);
        values.put(PREFIX + ".zone", "Asia/Seoul");
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate(PREFIX, MarketingDeliveryProperties.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(MarketingDeliveryProperties.class)
    static class PropertiesConfig {
    }
}
