package com.commercefoundry.apigateway.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/** 고객 폐기 시각 스위치의 기본값과 기동 거절 조건을 본다 ({@code security-guide.md} §7, #1939). */
class GatewayCustomerAccessCutoffPropertiesTest {

    private static final String PREFIX = "gateway.customer-access-cutoff";
    private static final String ENV = "GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED";

    @Test
    @DisplayName("아무것도 적지 않으면 꺼져 있다 — 클래스 기본값과 application.yml 이 같다")
    void disabledByDefault() {
        GatewayCustomerAccessCutoffProperties defaults =
            new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate(PREFIX, GatewayCustomerAccessCutoffProperties.class);

        assertThat(defaults.enabled()).isFalse();
        assertThat(bindApplicationYml(Map.of())).isEqualTo(defaults);
    }

    @Test
    @DisplayName("환경변수로 켠다")
    void enabledFromEnvironment() {
        assertThat(bindApplicationYml(Map.of(ENV, "true")).enabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"maybe", ""})
    @DisplayName("GATEWAY_CUSTOMER_ACCESS_CUTOFF_ENABLED 가 불리언이 아니거나 빈 값이면 바인딩에서 실패한다")
    void invalidEnabledValueFailsBinding(String value) {
        assertThatThrownBy(() -> bindApplicationYml(Map.of(ENV, value)))
            .isInstanceOf(BindException.class)
            .hasMessageContaining(PREFIX + ".enabled");
    }

    /** 실제 {@code application.yml} 위에 환경변수 자리를 얹어 바인딩한다. 셸 환경변수 · 시스템 프로퍼티는 빼 결과가 셸에 따라 바뀌지 않게 한다. */
    private static GatewayCustomerAccessCutoffProperties bindApplicationYml(Map<String, String> environment) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("test-environment", new HashMap<String, Object>(environment)));
        try {
            new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml")).forEach(env.getPropertySources()::addLast);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Binder.get(env).bindOrCreate(PREFIX, GatewayCustomerAccessCutoffProperties.class);
    }
}
