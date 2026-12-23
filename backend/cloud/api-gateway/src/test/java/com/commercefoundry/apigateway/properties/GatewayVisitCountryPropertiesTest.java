package com.commercefoundry.apigateway.properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.unit.DataSize;

/** 방문 국가 설정의 기본값과 기동 거절 조건을 본다 ({@code security-guide.md} §7-3, #226). 파일 상태는 여기서 보지 않는다 — {@code MmdbVisitCountryLookupTest} 가 본다. */
class GatewayVisitCountryPropertiesTest {

    private static final String PREFIX = "gateway.visit-country.";
    private static final String FILE = "/srv/geoip/country.mmdb";

    @Test
    @DisplayName("아무것도 적지 않으면 꺼져 있고 경로 없이 만들어진다")
    void disabledByDefault() {
        GatewayVisitCountryProperties properties = bind(Map.of());

        assertThat(properties.enabled()).isFalse();
        assertThat(properties.databasePath()).isEmpty();
        assertThat(properties.maxDatabaseAge()).isEqualTo(Duration.ofDays(45));
        assertThat(properties.refreshInterval()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.recordPath()).isEqualTo("country.iso_code");
        assertThat(properties.maxFileSize()).isEqualTo(DataSize.ofMegabytes(32));
    }

    @Test
    @DisplayName("application.yml 도 기본은 꺼짐 · 빈 경로이고 나머지 값은 클래스 기본값과 같다")
    void applicationYmlMatchesDefaults() {
        assertThat(bindApplicationYml(Map.of())).isEqualTo(bind(Map.of()));
    }

    @Test
    @DisplayName("환경변수 두 개로 켠다")
    void enabledFromEnvironment() {
        GatewayVisitCountryProperties properties = bindApplicationYml(Map.of(
            "GATEWAY_VISIT_COUNTRY_ENABLED", "true", "GATEWAY_VISIT_COUNTRY_DATABASE_PATH", " " + FILE + " "));

        assertThat(properties.enabled()).isTrue();
        assertThat(properties.databaseFile()).isEqualTo(Path.of(FILE));
        assertThat(properties.recordKeys()).containsExactly("country", "iso_code");
    }

    @Test
    @DisplayName("파일이 없어도 만들어진다 — 파일 상태는 기동 거절 사유가 아니다")
    void missingFileIsAccepted() {
        assertThat(bind(enabledWith("database-path", "/nonexistent/country.mmdb")).enabled()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "${GATEWAY_VISIT_COUNTRY_DATABASE_PATH}", "/srv/${GEOIP_DIR}/country.mmdb"})
    @DisplayName("켰는데 경로가 비었거나 풀리지 않았으면 기동하지 않는다")
    void enabledRequiresResolvedPath(String path) {
        assertRejected(enabledWith("database-path", path), "database-path");
    }

    @ParameterizedTest
    @ValueSource(strings = {"country.mmdb", "./country.mmdb", "geoip/country.mmdb"})
    @DisplayName("켰는데 상대 경로면 기동하지 않는다 — 작업 디렉터리에 따라 다른 파일을 읽지 않게")
    void enabledRejectsRelativePath(String path) {
        assertRejected(enabledWith("database-path", path), "절대 경로");
    }

    @ParameterizedTest
    @CsvSource({
        "max-database-age, 0d", "max-database-age, -1d", "refresh-interval, 0s", "refresh-interval, -5m", "max-file-size, 0MB", "max-file-size, -1MB"
    })
    @DisplayName("켰는데 기간 · 크기가 0 이하면 기동하지 않는다")
    void enabledRejectsNonPositiveValues(String name, String value) {
        assertRejected(enabledWith(name, value), name);
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "country.", ".iso_code", "country..iso_code", " "})
    @DisplayName("켰는데 record-path 에 빈 이름이 있으면 기동하지 않는다")
    void enabledRejectsBlankRecordKey(String recordPath) {
        assertThatThrownBy(() -> new GatewayVisitCountryProperties(true, FILE, Duration.ofDays(45), Duration.ofMinutes(5), recordPath, DataSize.ofMegabytes(32)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("record-path");
    }

    @Test
    @DisplayName("꺼져 있으면 나머지 값을 보지 않는다")
    void disabledIgnoresOtherValues() {
        assertThat(bind(Map.of(PREFIX + "database-path", "relative.mmdb", PREFIX + "refresh-interval", "0s", PREFIX + "max-file-size", "0MB")).enabled()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"maybe", ""})
    @DisplayName("GATEWAY_VISIT_COUNTRY_ENABLED 가 불리언이 아니거나 빈 값이면 바인딩에서 실패한다")
    void invalidEnabledValueFailsBinding(String value) {
        assertThatThrownBy(() -> bindApplicationYml(Map.of("GATEWAY_VISIT_COUNTRY_ENABLED", value)))
            .isInstanceOf(BindException.class)
            .hasMessageContaining("gateway.visit-country.enabled");
    }

    private static void assertRejected(Map<String, String> properties, String message) {
        assertThatThrownBy(() -> bind(properties))
            .isInstanceOf(BindException.class)
            .rootCause()
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(message);
    }

    private static Map<String, String> enabledWith(String name, String value) {
        Map<String, String> properties = new HashMap<>(Map.of(PREFIX + "enabled", "true", PREFIX + "database-path", FILE));
        properties.put(PREFIX + name, value);
        return properties;
    }

    private static GatewayVisitCountryProperties bind(Map<String, String> properties) {
        return new Binder(new MapConfigurationPropertySource(properties)).bindOrCreate("gateway.visit-country", GatewayVisitCountryProperties.class);
    }

    /** 실제 {@code application.yml} 위에 환경변수 자리를 얹어 바인딩한다. 셸 환경변수 · 시스템 프로퍼티는 빼 결과가 셸에 따라 바뀌지 않게 한다. */
    private static GatewayVisitCountryProperties bindApplicationYml(Map<String, String> environment) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("test-environment", new HashMap<String, Object>(environment)));
        try {
            new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml")).forEach(env.getPropertySources()::addLast);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Binder.get(env).bindOrCreate("gateway.visit-country", GatewayVisitCountryProperties.class);
    }
}
