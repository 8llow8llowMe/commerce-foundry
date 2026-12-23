package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;

/** 방문 분석 플래그가 문서의 환경변수 이름으로 실제 yml 에 연결되고, 값이 없으면 모두 꺼져 있는지 본다 (#226). */
class VisitAnalyticsEnvironmentTest {

    private static final Map<String, String> FLAGS = Map.of(
        "visit-analytics.enabled", "VISIT_ANALYTICS_ENABLED",
        "visit-analytics.country-read.enabled", "VISIT_ANALYTICS_COUNTRY_READ_ENABLED",
        "visit-analytics.country-retention.enabled", "VISIT_ANALYTICS_COUNTRY_RETENTION_ENABLED",
        "visit-analytics.country-collection.enabled", "VISIT_ANALYTICS_COUNTRY_COLLECTION_ENABLED",
        "visit-analytics.country-collection.gateway-header.enabled", "VISIT_ANALYTICS_COUNTRY_GATEWAY_HEADER_ENABLED");

    @Test
    void everyFlagIsOffWithoutEnvironmentValues() throws IOException {
        var environment = environment(Map.of());

        assertThat(FLAGS.keySet()).allSatisfy(flag -> assertThat(environment.getProperty(flag)).as(flag).isEqualTo("false"));
    }

    @Test
    void eachEnvironmentKeyTurnsOnOnlyItsOwnFlag() throws IOException {
        for (var target : FLAGS.entrySet()) {
            var environment = environment(Map.of(target.getValue(), "true"));

            assertThat(FLAGS.keySet()).allSatisfy(flag ->
                assertThat(environment.getProperty(flag)).as("%s 만 켰을 때 %s", target.getValue(), flag).isEqualTo(String.valueOf(flag.equals(target.getKey()))));
        }
    }

    /** SystemEnvironmentPropertySource 는 키 이름을 스스로 변환해 yml 누락을 가린다 — 로컬 .env 처럼 이름 그대로 넣는다. */
    private static MockEnvironment environment(Map<String, Object> values) throws IOException {
        var environment = new MockEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("visit-analytics-env", values));
        for (var source : new YamlPropertySourceLoader().load("operations-yml", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        return environment;
    }
}
