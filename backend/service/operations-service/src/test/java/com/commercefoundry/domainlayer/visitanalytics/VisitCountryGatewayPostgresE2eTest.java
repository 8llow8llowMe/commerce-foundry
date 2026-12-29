package com.commercefoundry.domainlayer.visitanalytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.visitanalytics.adapter.in.scheduler.VisitAnalyticsRetentionScheduler;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.VisitAnalyticsTestPostgres;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1", "spring.jpa.hibernate.ddl-auto=validate",
    "visit-analytics.enabled=true", "visit-analytics.country-read.enabled=true",
    "visit-analytics.country-retention.enabled=true", "visit-analytics.country-collection.enabled=true",
    "visit-analytics.country-collection.gateway-header.enabled=true"
})
@ActiveProfiles("test")
@MockitoBean(types = VisitAnalyticsRetentionScheduler.class)
@EnabledWithDockerOrOnCi
@ResourceLock(VisitAnalyticsTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class VisitCountryGatewayPostgresE2eTest {

    private static final LocalDate REPORT_DAY = LocalDate.of(2026, 12, 7);

    @ServiceConnection
    private static final PostgreSQLContainer POSTGRES = VisitAnalyticsTestPostgres.instance();

    @LocalServerPort private int operationsPort;
    @Autowired private JdbcTemplate jdbc;
    @TempDir private Path directory;

    @AfterEach
    void cleanCommittedFixtures() {
        VisitAnalyticsTestPostgres.cleanCommittedFixtures(jdbc);
        VisitAnalyticsTestPostgres.assertEmpty(jdbc);
    }

    @Test
    void routesCountryToPostgresAndAdminReportWithoutCountingReplaysOrOptOut() throws Exception {
        VisitAnalyticsTestPostgres.assertEmpty(jdbc);
        var id = UUID.randomUUID();

        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var gateway = startGateway();
            try {
                int gatewayPort = awaitGateway(gateway);

                collect(client, gatewayPort, "198.51.100.7", id, true);
                assertOnlyKoreanLanding(id);
                assertAdminCountryReport(client);

                // 합성 MMDB에서 이 주소는 US다. 최초 UUID만 유지되어야 한다.
                collect(client, gatewayPort, "203.0.113.9", id, true);
                collect(client, gatewayPort, "203.0.113.9", UUID.randomUUID(), false);

                assertOnlyKoreanLanding(id);
                assertAdminCountryReport(client);
            } finally {
                stopGateway(gateway);
            }
        }
    }

    private static void collect(HttpClient client, int port, String address, UUID id, boolean consent) throws Exception {
        var request = HttpRequest.newBuilder(uri(port, "/api/v1/analytics/events"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/json")
            .header("User-Agent", "Mozilla/5.0")
            .header("X-Forwarded-For", address)
            .POST(HttpRequest.BodyPublishers.ofString("""
                {"type":"PAGE_VIEW","eventId":"%s","page":"HOME","landing":true,"consent":%s}
                """.formatted(id, consent)))
            .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("Gateway collection response: %s", response.body()).isEqualTo(204);
    }

    private void assertOnlyKoreanLanding(UUID id) {
        assertThat(jdbc.query("select * from operations.visit_country_daily", (row, number) -> List.of(
            row.getObject("visit_day", LocalDate.class), row.getString("country_code"), row.getLong("landing_count"))))
            .containsExactly(List.of(REPORT_DAY, "KR", 1L));
        assertThat(jdbc.query("select * from operations.visit_event_receipt", (row, number) -> List.of(
            row.getObject("event_id", UUID.class), row.getObject("visit_day", LocalDate.class))))
            .containsExactly(List.of(id, REPORT_DAY));
        assertThat(jdbc.query("select visit_day, page, view_count, landing_count from operations.visit_page_daily",
            (row, number) -> List.of(row.getObject("visit_day", LocalDate.class), row.getString("page"),
                row.getLong("view_count"), row.getLong("landing_count"))))
            .containsExactly(List.of(REPORT_DAY, "HOME", 1L, 1L));
    }

    private void assertAdminCountryReport(HttpClient client) throws Exception {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        var request = HttpRequest.newBuilder(uri(operationsPort, "/api/v1/admin/analytics/countries?from=%s&to=%s"
                .formatted(REPORT_DAY, REPORT_DAY)))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + token)
            .GET()
            .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("Operations admin report: %s", response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        var data = JsonMapper.builder().build().readTree(response.body()).required("dataBody");
        assertThat(data.required("totalVisits").asLong()).isEqualTo(1);
        var rows = data.required("rows");
        assertThat(rows.size()).isEqualTo(1);
        assertThat(rows.get(0).required("countryCode").asString()).isEqualTo("KR");
        assertThat(rows.get(0).required("visits").asLong()).isEqualTo(1);
    }

    private Process startGateway() throws Exception {
        String classpath = System.getProperty("visit.country.gateway.classpath");
        assertThat(classpath).as("Gradle Gateway test runtime classpath").isNotBlank();
        // Windows에서도 긴 Gradle 클래스패스가 프로세스 명령행 상한을 넘지 않게 한다.
        Path args = directory.resolve("gateway.args");
        Files.writeString(args, "-cp\n\"" + classpath.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n"
            + "com.commercefoundry.apigateway.visitcountry.VisitCountryGatewayTestServer\n",
            Charset.forName(System.getProperty("native.encoding", "UTF-8")));
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        var builder = new ProcessBuilder(java.toString(), "-Xmx256m", "-XX:ActiveProcessorCount=2",
            "@" + args, Integer.toString(operationsPort), directory.resolve("gateway.port").toString());
        builder.environment().clear();
        return builder.directory(directory.toFile()).redirectErrorStream(true)
            .redirectOutput(directory.resolve("gateway.log").toFile()).start();
    }

    private int awaitGateway(Process gateway) throws Exception {
        Path ready = directory.resolve("gateway.port");
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (gateway.isAlive() && System.nanoTime() < deadline) {
            if (Files.exists(ready)) {
                String port = Files.readString(ready);
                if (port.endsWith("\n")) {
                    return Integer.parseInt(port.strip());
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Gateway did not publish its loopback port:\n"
            + Files.readString(directory.resolve("gateway.log")));
    }

    private static void stopGateway(Process gateway) throws Exception {
        try {
            gateway.getOutputStream().close();
            if (gateway.waitFor(10, TimeUnit.SECONDS)) {
                return;
            }
        } finally {
            if (gateway.isAlive()) {
                gateway.destroyForcibly();
                assertThat(gateway.waitFor(10, TimeUnit.SECONDS)).as("Gateway process exited").isTrue();
            }
        }
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    @TestConfiguration
    static class SeoulMidnightClock {
        @Bean
        @Primary
        Clock visitCountryClock() {
            return Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneOffset.UTC);
        }
    }
}
