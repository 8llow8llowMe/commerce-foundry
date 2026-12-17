package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/** 시험 값은 합성 일정이다 — 실제 쇼핑몰 영업시간이 아니다. */
class SupportBusinessHoursPropertiesTest {

    private static final String PREFIX = "store.support.business-hours.";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SupportBusinessHoursProperties.class)
    static class Config {
    }

    @Test
    void defaultsToDisabledWithoutAnySchedule() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(SupportBusinessHoursProperties.class);
            assertThat(properties.enabled()).isFalse();
            assertThat(properties.businessHours()).isEmpty();
            assertThat(properties.expectedResponseMinutes()).isNull();
        });
    }

    @Test
    void shippedYamlKeepsItDisabledWhenNoVariableIsSet() {
        withShippedYaml(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(SupportBusinessHoursProperties.class);
            assertThat(properties.enabled()).isFalse();
            assertThat(properties.businessHours()).isEmpty();
        });
    }

    @Test
    void emptyEnabledVariableMeansDisabled() {
        withShippedYaml(Map.of("STORE_SUPPORT_BUSINESS_HOURS_ENABLED", "")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SupportBusinessHoursProperties.class).enabled()).isFalse();
        });
    }

    /** 배포는 환경변수로 넣는다 — application.yml 의 자리표시자를 거쳐 요일 Map 까지 실제로 묶이는지 고정한다. */
    @Test
    void environmentVariablesBindThroughTheShippedYamlIntoTheWeeklyMap() {
        Map<String, Object> env = new HashMap<>();
        env.put("STORE_SUPPORT_BUSINESS_HOURS_ENABLED", "true");
        env.put("STORE_SUPPORT_BUSINESS_HOURS_ZONE", "Asia/Seoul");
        env.put("STORE_SUPPORT_BUSINESS_HOURS_MONDAY", "09:00-12:00, 13:00-18:00");
        env.put("STORE_SUPPORT_BUSINESS_HOURS_SATURDAY", "22:00-02:00");
        env.put("STORE_SUPPORT_BUSINESS_HOURS_CLOSED_DATES", "2026-12-28");
        env.put("STORE_SUPPORT_EXPECTED_RESPONSE_MINUTES", "30");

        withShippedYaml(env).run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(SupportBusinessHoursProperties.class);
            assertThat(properties.expectedResponseMinutes()).isEqualTo(30);
            var hours = properties.businessHours().orElseThrow();
            assertThat(hours.zone()).isEqualTo(SEOUL);
            assertThat(hours.isOpen(seoul("2026-12-21T10:00"))).isTrue();
            assertThat(hours.isOpen(seoul("2026-12-21T12:30"))).isFalse();
            assertThat(hours.isOpen(seoul("2026-12-22T10:00"))).isFalse();
            assertThat(hours.isOpen(seoul("2026-12-27T01:00"))).isTrue();
            assertThat(hours.isOpen(seoul("2026-12-28T10:00"))).isFalse();
        });
    }

    @Test
    void directPropertyKeysBindTheSameWay() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "zone=UTC", PREFIX + "weekly.friday=00:00-00:00")
            .run(context -> {
                assertThat(context).hasNotFailed();
                var hours = context.getBean(SupportBusinessHoursProperties.class).businessHours().orElseThrow();
                assertThat(hours.isOpen(Instant.parse("2026-12-18T23:59:00Z"))).isTrue();
            });
    }

    @Test
    void disabledIgnoresMalformedValues() {
        runner.withPropertyValues(PREFIX + "zone=Not/AZone", PREFIX + "weekly.monday=nine-to-six", PREFIX + "expected-response-minutes=0")
            .run(context -> assertThat(context).hasNotFailed());
        // 숫자 칸도 문자열로 받아 켜졌을 때만 읽는다 — 꺼진 채 잘못 넣은 값이 기동을 막지 않는다
        runner.withPropertyValues(PREFIX + "expected-response-minutes=thirty").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(SupportBusinessHoursProperties.class).expectedResponseMinutes()).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "zone=",
        "zone=Not/AZone",
        "weekly.monday=",
        "weekly.monday=9:00-18:00",
        "weekly.monday=09:00~18:00",
        "weekly.monday=09:00-24:00",
        "weekly.monday=09:00-18:00,",
        "weekly.monday=09:00-12:00,11:00-13:00",
        "weekly.monday=22:00-02:00,23:00-23:30",
        "closed-dates=2026-13-01",
        "expected-response-minutes=0",
        "expected-response-minutes=1441",
        "expected-response-minutes=thirty"
    })
    void refusesToStartWhenEnabledWithAnInvalidSchedule(String override) {
        Map<String, String> values = new HashMap<>(Map.of("enabled", "true", "zone", "Asia/Seoul", "weekly.monday", "09:00-18:00"));
        String[] pair = override.split("=", 2);
        values.put(pair[0], pair[1]);
        runner.withPropertyValues(values.entrySet().stream().map(entry -> PREFIX + entry.getKey() + "=" + entry.getValue()).toArray(String[]::new))
            .run(context -> {
                assertThat(context).hasFailed();
                // 바인딩 실패 문구가 아니라 검증이 던진 원인 문구에 설정 키가 있어야 운영자가 고칠 곳을 안다
                assertThat(causes(context.getStartupFailure())).anySatisfy(message -> assertThat(message).startsWith("store.support.business-hours"));
            });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 1440})
    void acceptsTheExpectedResponseBoundaries(int minutes) {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "zone=Asia/Seoul", PREFIX + "weekly.monday=09:00-18:00",
                PREFIX + "expected-response-minutes=" + minutes)
            .run(context -> assertThat(context.getBean(SupportBusinessHoursProperties.class).expectedResponseMinutes()).isEqualTo(minutes));
    }

    private ApplicationContextRunner withShippedYaml(Map<String, Object> env) {
        return runner.withInitializer(context -> {
            var sources = context.getEnvironment().getPropertySources();
            sources.addFirst(new SystemEnvironmentPropertySource("test-environment", env));
            try {
                new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml")).forEach(sources::addLast);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    private static List<String> causes(Throwable failure) {
        List<String> messages = new ArrayList<>();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.add(String.valueOf(cause.getMessage()));
        }
        return messages;
    }

    private static Instant seoul(String localDateTime) {
        return LocalDateTime.parse(localDateTime).atZone(SEOUL).toInstant();
    }
}
