package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.global.properties.AdminPasswordResetProperties;
import com.commercefoundry.global.properties.CustomerPasswordResetProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** 환경변수 이름 → {@code application.yml} → 프로퍼티 바인딩과 Compose 전달을 본다 (#1879). Docker · Compose CLI 를 쓰지 않는다. */
class CustomerPasswordResetEnvironmentTest {

    private static final Map<String, Object> ENABLED = Map.of(
        "AUTH_CUSTOMER_PASSWORD_RESET_ENABLED", "true",
        "AUTH_CUSTOMER_PASSWORD_RESET_URL", "https://shop.example.com/password-reset",
        "AUTH_ADMIN_PASSWORD_RESET_SMTP_HOST", "smtp.example.com",
        "AUTH_ADMIN_PASSWORD_RESET_SMTP_PORT", "2525",
        "AUTH_ADMIN_PASSWORD_RESET_SMTP_USERNAME", "fixture-user",
        "AUTH_ADMIN_PASSWORD_RESET_SMTP_PASSWORD", "test-only-not-a-credential",
        "AUTH_ADMIN_PASSWORD_RESET_SENDER", "no-reply@example.com",
        // base64("customer-reset-test-only-hash-key"). 테스트 전용이다. 비밀이 아니다
        "AUTH_LOGIN_GUARD_HASH_KEY", "Y3VzdG9tZXItcmVzZXQtdGVzdC1vbmx5LWhhc2gta2V5");

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({AdminPasswordResetProperties.class, CustomerPasswordResetProperties.class})
    static class ResetConfiguration {
    }

    @Test
    @DisplayName("아무것도 넣지 않으면 꺼진 채로 뜬다")
    void disabledByDefault() throws IOException {
        runner(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CustomerPasswordResetProperties.class).enabled()).isFalse();
        });
    }

    @Test
    @DisplayName("운영자 재설정이 꺼져 있어도 고객 재설정만 켤 수 있고, SMTP · 발신자는 운영자 변수를 읽는다")
    void customerOnly() throws IOException {
        runner(ENABLED).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(AdminPasswordResetProperties.class).enabled()).isFalse();
            CustomerPasswordResetProperties properties = context.getBean(CustomerPasswordResetProperties.class);
            assertThat(properties.enabled()).isTrue();
            assertThat(properties.resetUrl()).isEqualTo("https://shop.example.com/password-reset");
            assertThat(properties.smtpHost()).isEqualTo("smtp.example.com");
            assertThat(properties.smtpPort()).isEqualTo(2525);
            assertThat(properties.smtpUsername()).isEqualTo("fixture-user");
            assertThat(properties.sender()).isEqualTo("no-reply@example.com");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTH_CUSTOMER_PASSWORD_RESET_URL", "AUTH_ADMIN_PASSWORD_RESET_SMTP_HOST", "AUTH_ADMIN_PASSWORD_RESET_SMTP_USERNAME",
        "AUTH_ADMIN_PASSWORD_RESET_SMTP_PASSWORD", "AUTH_ADMIN_PASSWORD_RESET_SENDER", "AUTH_LOGIN_GUARD_HASH_KEY"})
    @DisplayName("켰는데 필수값이 하나라도 없으면 기동하지 않는다")
    void enabledRequires(String missing) throws IOException {
        Map<String, Object> environment = new HashMap<>(ENABLED);
        environment.remove(missing);
        runner(environment).run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"auth-service-dev", "auth-service-prod"})
    @DisplayName("Compose 가 dev · prod 에 고객 재설정 스위치 · 주소와 함께 쓰는 변수를 넘기고, 기본은 꺼짐이다")
    void composePassesVariables(String service) throws IOException {
        Map<?, ?> root = new Yaml(new SafeConstructor(new LoaderOptions())).load(Files.readString(Path.of("docker-compose-auth-service.yml")));
        Map<?, ?> environment = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) root.get("services")).get(service)).get("environment");

        assertThat(environment.get("AUTH_CUSTOMER_PASSWORD_RESET_ENABLED")).isEqualTo("${AUTH_CUSTOMER_PASSWORD_RESET_ENABLED:-false}");
        assertThat(environment.get("AUTH_CUSTOMER_PASSWORD_RESET_URL")).isEqualTo("${AUTH_CUSTOMER_PASSWORD_RESET_URL:-}");
        assertThat(environment.keySet().stream().map(String::valueOf).toList()).containsAll(ENABLED.keySet());
    }

    private static ApplicationContextRunner runner(Map<String, Object> environment) throws IOException {
        List<PropertySource<?>> application = new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"));
        return new ApplicationContextRunner().withUserConfiguration(ResetConfiguration.class).withInitializer(context -> {
            var sources = context.getEnvironment().getPropertySources();
            sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            sources.addFirst(new MapPropertySource("test-environment", environment));
            application.forEach(sources::addLast);
        });
    }
}
