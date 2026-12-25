package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;

/** 배포 환경 변수가 실제 {@code application.yml} 을 거쳐 플래그까지 닿는지 본다 (#879) — 키 이름이 어긋나면 켜도 조용히 꺼진 채로 남는다. */
class ClaimUnreconciledRefundPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ClaimUnreconciledRefundProperties.class)
    static class Config {
    }

    private static boolean enabledWith(Map<String, Object> environment) {
        boolean[] enabled = new boolean[1];
        new ApplicationContextRunner().withUserConfiguration(Config.class).withInitializer(context -> load(context, environment))
            .run(context -> enabled[0] = context.getBean(ClaimUnreconciledRefundProperties.class).enabled());
        return enabled[0];
    }

    private static void load(ConfigurableApplicationContext context, Map<String, Object> environment) {
        var sources = context.getEnvironment().getPropertySources();
        sources.addFirst(new MapPropertySource("deployed-environment", environment));
        try {
            new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml")).forEach(sources::addLast);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    @DisplayName("기본은 꺼짐이고 ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED=true 일 때만 켜진다")
    void environmentVariableTurnsItOn() {
        assertThat(enabledWith(Map.of())).isFalse();
        assertThat(enabledWith(Map.of("ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED", "true"))).isTrue();
        assertThat(enabledWith(Map.of("ORDER_CLAIM_UNRECONCILED_REFUND_ENABLED", "false"))).isFalse();
    }
}
