package com.commercefoundry.domainlayer.notification.application.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.context.support.StandardServletEnvironment;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 실제 Operations 정기 점검부터 PostgreSQL, Next BFF, Chromium까지 경유하는 #229 선택 실행 시험.
 * <p>Docker와 PostgreSQL 17, Java 21, Node 24, 로컬 Chromium이 필요하다. 먼저 저장소의 {@code frontend/}에서
 * {@code pnpm --filter @cf/admin build}를 실행한다. {@code backend/}에서 아래 명령으로 시험을 실행한다.
 * <pre>
 * driver_dir=$(mktemp -d)
 * npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
 * CF_LOW_STOCK_SCHEDULER_BROWSER=1 NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
 *   ./gradlew :service:operations-service:cleanTest :service:operations-service:test \
 *   --tests '*LowStockSchedulerBrowserPostgresTest' --no-build-cache
 * </pre>
 * <p>기본 2분 초기 지연을 그대로 기다린다. 3231 포트를 사용 중이면
 * {@code CF_LOW_STOCK_NOTIFICATION_PORT}에 다른 어드민 루프백 포트를 지정한다.
 */
@EnabledIfEnvironmentVariable(named = "CF_LOW_STOCK_SCHEDULER_BROWSER", matches = "1")
@Testcontainers
@EnabledWithDockerOrOnCi
class LowStockSchedulerBrowserPostgresTest {

    private static final String LOOPBACK = "127.0.0.1";
    private static final long MEMBER_ID = TestTokens.MEMBER_ID;
    private static final String RECIPIENTS = "/internal/v1/admin-notification-recipients?size=100";
    private static final String CANDIDATES = "/internal/v1/stocks/low?afterSkuId=0&size=100";
    private static final Path FRONTEND = Path.of("../../../frontend").toAbsolutePath().normalize();
    private static final String BROWSER_SCRIPT = "apps/admin/src/components/notification/LowStockScheduler.browser.mjs";
    private static final Pattern BROWSER_RESULT = Pattern.compile("(?m)^# CF_LOW_STOCK_SCHEDULER_RESULT ([0-9]+) ([1-9][0-9]*)$");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @TempDir
    Path logs;

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS)
    void scheduledScanCommitsAndPushesTheSameNotificationThatTheBrowserCanRead() throws Exception {
        var upstream = new WireMockServer(wireMockConfig().bindAddress(LOOPBACK).dynamicPort());
        upstream.start();
        try {
            stubUpstreams(upstream);
            try (var operations = startOperations(loopback(upstream.port()))) {
                int port = ((WebServerApplicationContext) operations).getWebServer().getPort();
                var jdbc = operations.getBean(JdbcTemplate.class);
                BrowserResult result;
                try {
                    result = runBrowser(loopback(port), upstream);
                } catch (AssertionError failure) {
                    long savedCount;
                    try {
                        savedCount = jdbc.queryForObject("""
                            select count(*) from operations.notification
                            where recipient_member_id = ? and source_type = 'LOW_STOCK_ALERT'
                            """, Long.class, MEMBER_ID);
                    } catch (DataAccessException diagnosticFailure) {
                        failure.addSuppressed(diagnosticFailure);
                        throw failure;
                    }
                    throw new AssertionError("Stored low-stock notices after browser failure: " + savedCount, failure);
                }
                assertThat(upstream.getAllServeEvents()).hasSize(2);
                assertUpstreamCall(upstream, RECIPIENTS, "auth-service", result.readyAt());
                assertUpstreamCall(upstream, CANDIDATES, "product-service", result.readyAt());
                assertThat(jdbc.queryForList("""
                    select cast(id as text) from operations.notification
                    where recipient_member_id = ? and source_type = 'LOW_STOCK_ALERT'
                    """, String.class, MEMBER_ID)).containsExactly(result.notificationId());
            }
        } finally {
            upstream.stop();
        }
    }

    private static void stubUpstreams(WireMockServer upstream) {
        upstream.stubFor(get(urlEqualTo(RECIPIENTS)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
            {"dataHeader":{"success":true},"dataBody":{"memberIds":["%d"]}}
            """.formatted(MEMBER_ID))));
        upstream.stubFor(get(urlEqualTo(CANDIDATES)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
            {"dataHeader":{"success":true},"dataBody":{"observedAt":"{{now format="yyyy-MM-dd'T'HH:mm:ss.SSSXXX" timezone='UTC'}}",
             "contents":[{"skuId":"11"},{"skuId":"12"}],"hasNext":false,"nextAfterSkuId":null}}
            """).withTransformers("response-template")));
    }

    private static ConfigurableApplicationContext startOperations(String upstreamOrigin) {
        var environment = new StandardServletEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        return new SpringApplicationBuilder(OperationsServiceApplication.class)
            .environment(environment)
            .registerShutdownHook(false)
            .run(
                "--spring.config.location=classpath:/", "--spring.profiles.active=test",
                "--server.port=0", "--server.address=" + LOOPBACK,
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.cloud.discovery.enabled=false", "--eureka.client.enabled=false", "--commerce.messaging.enabled=false",
                "--operations.jobs.worker.enabled=false", "--operations.jobs.planner.enabled=false",
                "--ai.enabled=false", "--storage.enabled=false",
                "--spring.cloud.openfeign.client.config.notificationRecipientClient.url=" + upstreamOrigin,
                "--spring.cloud.openfeign.client.config.lowStockObservationClient.url=" + upstreamOrigin,
                "--operations.notifications.low-stock-alert.enabled=true"
            );
    }

    private BrowserResult runBrowser(String operationsOrigin, WireMockServer upstream) throws Exception {
        assertThat(FRONTEND.resolve(BROWSER_SCRIPT)).isRegularFile();
        var builder = new ProcessBuilder("node", "--test", "--test-isolation=none", "--test-reporter=tap", BROWSER_SCRIPT);
        builder.directory(FRONTEND.toFile());
        var environment = builder.environment();
        environment.clear();
        for (String name : List.of("PATH", "NODE_PATH", "CHROMIUM_PATH", "CF_LOW_STOCK_NOTIFICATION_PORT")) {
            String value = System.getenv(name);
            if (value != null) {
                environment.put(name, value);
            }
        }
        environment.put("GATEWAY_URL", operationsOrigin);
        environment.put("CF_SCHEDULER_BROWSER_TOKEN", TestTokens.issuer(Instant.now()).issueAccessToken(MEMBER_ID, MemberRole.ADMIN).tokenValue());
        Path output = logs.resolve("low-stock-scheduler-browser.log");
        Process child = builder.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            boolean finished = child.waitFor(255, TimeUnit.SECONDS);
            String browserLog = Files.readString(output);
            assertThat(finished).as("Browser did not finish in time%n%s", diagnostic(browserLog, upstream)).isTrue();
            assertThat(child.exitValue()).as("Browser failed%n%s", diagnostic(browserLog, upstream)).isZero();
            var result = BROWSER_RESULT.matcher(browserLog);
            assertThat(result.find()).as("Missing browser readiness time and persisted ID%n%s", browserLog).isTrue();
            return new BrowserResult(Long.parseLong(result.group(1)), result.group(2));
        } finally {
            stop(child);
        }
    }

    private static String diagnostic(String browserLog, WireMockServer upstream) {
        var calls = upstream.getAllServeEvents().stream()
            .map(event -> event.getRequest().getMethod() + " " + event.getRequest().getUrl() + " -> " + event.getResponse().getStatus())
            .toList();
        return browserLog + System.lineSeparator() + "WireMock calls: " + calls;
    }

    private static void assertUpstreamCall(WireMockServer upstream, String path, String audience, long readyAt) {
        assertThat(upstream.findAll(getRequestedFor(urlEqualTo(path)))).singleElement().satisfies(request -> {
            var calledAt = request.getLoggedDate().toInstant();
            assertThat(calledAt.toEpochMilli()).as("%s was requested after browser readiness", path).isGreaterThanOrEqualTo(readyAt);
            String bearer = request.getHeader("Authorization");
            assertThat(bearer != null && bearer.startsWith("Bearer ")).as("Internal bearer for %s", audience).isTrue();
            var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.fixed(calledAt, ZoneOffset.UTC));
            var jwt = decoder.decode(bearer.substring("Bearer ".length()));
            assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
            assertThat(jwt.getAudience()).containsExactly(audience);
        });
    }

    private static void stop(Process child) throws InterruptedException {
        var descendants = child.descendants().toList();
        try {
            descendants.forEach(ProcessHandle::destroy);
            if (child.isAlive()) {
                child.destroy();
                child.waitFor(5, TimeUnit.SECONDS);
            }
        } finally {
            descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            if (child.isAlive()) {
                child.destroyForcibly();
            }
        }
    }

    private static String loopback(int port) {
        return "http://" + LOOPBACK + ":" + port;
    }

    private record BrowserResult(long readyAt, String notificationId) {
    }
}
