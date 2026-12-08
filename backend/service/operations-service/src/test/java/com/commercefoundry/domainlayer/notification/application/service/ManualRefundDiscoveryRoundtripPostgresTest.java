package com.commercefoundry.domainlayer.notification.application.service;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestKeys;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.ScheduledTask;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@EnabledWithDockerOrOnCi
class ManualRefundDiscoveryRoundtripPostgresTest {

    private static final long RECIPIENT = 910_001L;
    private static final long OTHER_ADMIN = 910_002L;
    private static final String RECIPIENTS = "/internal/v1/admin-notification-recipients";
    private static final String ORDER_LIST = "/api/v1/admin/claims/manual-refund-reconciliations";
    private static final String INBOX = "/api/v1/admin/notifications";
    private static final String LINK = "/admin/payments/refund-reconciliations";
    private static final String ALERT_SOURCE = "MANUAL_REFUND_RECONCILIATION";
    private static final Pattern TOMCAT_PORT = Pattern.compile("Tomcat started on port (\\d+)");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @TempDir Path processLogs;

    @Test
    void scheduledDiscoveryDistinguishesPendingAndPermanentRefundsAndNotifiesTheAuthorizedRecipient() throws Exception {
        var operationsDb = new JdbcTemplate(dataSource(POSTGRES.getJdbcUrl()));
        var paymentSource = createDatabase("payment");
        var paymentDb = new JdbcTemplate(paymentSource);
        var orderSource = createDatabase("order");
        var orderDb = new JdbcTemplate(orderSource);
        var auth = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
        auth.start();
        auth.stubFor(get(urlPathEqualTo(RECIPIENTS)).willReturn(jsonResponse("""
            {"dataHeader":{"success":true},"dataBody":{"memberIds":["%d"]}}
            """.formatted(RECIPIENT), 200)));
        try (var payment = start("payment", paymentSource, "--payment.enabled=false", "--toss.base-url=" + auth.baseUrl());
             var order = start("order", orderSource, "--order.manual-refund-reconciliation.enabled=true",
                 "--order.manual-refund-reconciliation.interval=2s", "--order.manual-refund-reconciliation.grace=2s",
                 "--order.payment-expiry.sweep.enabled=false", "--order.purchase-confirmation.auto.enabled=false",
                 "--spring.cloud.openfeign.client.config.manualRefundReconciliationClient.url=" + payment.url());
             var operations = startOperations(scanningOrderUrl(order, orderDb), auth.baseUrl());
             var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            String orderUrl = order.url();
            String operationsUrl = loopback(((WebServerApplicationContext) operations).getWebServer().getPort());
            // 두 스케줄의 실제 첫 실행으로 빈 원장 기준선을 만든다. 다음 알림 틱은 주문 관측 커밋 뒤 직접 실행한다.
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                order.requireRunning();
                assertThat(acceptedGeneration(operationsDb)).isPositive();
            });
            ScheduledTask alertTask = alertTask(operations);
            alertTask.cancel(false);
            long baselineGeneration = acceptedGeneration(operationsDb);
            assertThat(contents(http, operationsUrl, INBOX, RECIPIENT)).isEmpty();

            seedOrders(orderDb);
            var originalOrders = orderDb.queryForList("select * from orders.orders order by id");
            var originalClaims = orderDb.queryForList("select * from orders.claim order by id");
            seedLedger(paymentDb);
            var originalLedger = paymentDb.queryForList("select * from payment.payment_cancel order by claim_id");

            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
                order.requireRunning();
                assertThat(contents(http, orderUrl, ORDER_LIST, RECIPIENT))
                    .extracting(row -> row.path("claimId").stringValue(), row -> row.at("/reason/code").stringValue())
                    .containsExactlyInAnyOrder(tuple("91011", "PERMANENT_DIVERGENCE"), tuple("91012", "PENDING"),
                        tuple("91013", "RESTORATION_FAILED"));
            });

            alertTask.getTask().getRunnable().run();
            assertThat(acceptedGeneration(operationsDb)).isGreaterThan(baselineGeneration);
            var inbox = contents(http, operationsUrl, INBOX, RECIPIENT);
            assertThat(inbox)
                .extracting(row -> row.at("/severity/code").stringValue(), row -> row.path("title").stringValue(),
                    row -> row.path("linkPath").stringValue())
                .containsExactlyInAnyOrder(
                    tuple("CRITICAL", "외부 환불과 주문 클레임의 영구 불일치가 관측되었습니다. 수동 환불 대사 목록을 확인해 주세요.", LINK),
                    tuple("WARNING", "외부 환불 후 재고 복원 실패가 관측되었습니다. 수동 환불 대사 목록을 확인해 주세요.", LINK));
            var savedIds = operationsDb.queryForList("""
                select cast(id as text) from operations.notification where source_type = ? and recipient_member_id = ?
                """, String.class, ALERT_SOURCE, RECIPIENT);
            assertThat(inbox).extracting(row -> row.path("notificationId").stringValue()).containsExactlyInAnyOrderElementsOf(savedIds);
            assertThat(contents(http, operationsUrl, INBOX, OTHER_ADMIN)).isEmpty();

            assertThat(orderDb.queryForList("select * from orders.orders order by id")).isEqualTo(originalOrders);
            assertThat(orderDb.queryForList("select * from orders.claim order by id")).isEqualTo(originalClaims);
            assertThat(paymentDb.queryForList("select * from payment.payment_cancel order by claim_id")).isEqualTo(originalLedger);
            verifyRecipientRequests(auth);
        } finally {
            auth.stop();
        }
    }

    private static void verifyRecipientRequests(WireMockServer auth) {
        var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.properties("auth-service"), Clock.systemUTC());
        // 이 서버는 수신자 조회와 PG 차단용 주소로만 쓰인다. 두 수신자 GET 외 요청이 있으면 실패한다.
        assertThat(auth.getAllServeEvents()).hasSize(2).allSatisfy(event -> {
            var request = event.getRequest();
            assertThat(request.getMethod().getName()).isEqualTo("GET");
            var uri = URI.create(request.getUrl());
            assertThat(uri.getPath()).isEqualTo(RECIPIENTS);
            assertThat(uri.getQuery().split("&")).containsExactlyInAnyOrder("size=100", "authority=SETTLEMENT_READ");
            String authorization = request.getHeader("Authorization");
            assertThat(authorization != null && authorization.startsWith("Bearer ")).isTrue();
            assertThat(decoder.decode(authorization.substring(7)).getClaimAsString("iss")).isEqualTo("operations-service");
        });
    }

    private static String scanningOrderUrl(ServiceProcess order, JdbcTemplate jdbc) {
        String url = order.url();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            order.requireRunning();
            assertThat(jdbc.queryForObject("select coalesce(max(generation), 0) from orders.manual_refund_scan_cursor", Long.class)).isPositive();
        });
        return url;
    }

    private static long acceptedGeneration(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select coalesce(max(last_generation), 0) from operations.manual_refund_alert_state", Long.class);
    }

    private static ScheduledTask alertTask(ConfigurableApplicationContext context) {
        return context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().stream()
            .filter(task -> task.getTask().getRunnable() instanceof SchedulingAwareRunnable runnable
                && "manualRefundAlertTaskScheduler".equals(runnable.getQualifier()))
            .findFirst().orElseThrow();
    }

    private static List<JsonNode> contents(HttpClient http, String base, String path, long member) throws IOException, InterruptedException {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(member, MemberRole.ADMIN).tokenValue();
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(5))
            .header("Authorization", "Bearer " + token).GET().build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s 응답: %s", path, response.body()).isEqualTo(200);
        var contents = JSON.readTree(response.body()).at("/dataBody/contents");
        assertThat(contents.isArray()).isTrue();
        return List.copyOf(contents.values());
    }

    private static ConfigurableApplicationContext startOperations(String orderUrl, String authUrl) {
        return new SpringApplicationBuilder(OperationsServiceApplication.class).registerShutdownHook(false).run(
            "--spring.profiles.active=test", "--server.port=0", "--server.address=127.0.0.1",
            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
            "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.jpa.hibernate.ddl-auto=validate",
            "--commerce.messaging.enabled=false", "--operations.jobs.worker.enabled=false", "--operations.jobs.planner.enabled=false",
            "--operations.notifications.manual-refund-alert.enabled=true", "--operations.notifications.manual-refund-alert.initial-delay=1s",
            "--spring.cloud.openfeign.client.config.manualRefundAlertObservationClient.url=" + orderUrl,
            "--spring.cloud.openfeign.client.config.notificationRecipientClient.url=" + authUrl);
    }

    private ServiceProcess start(String service, DriverManagerDataSource db, String... properties) throws IOException {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx384m",
            "-jar", System.getProperty("refund.roundtrip." + service + "Jar"),
            "--spring.profiles.active=test", "--server.port=0", "--server.address=127.0.0.1",
            "--spring.cloud.discovery.enabled=false", "--eureka.client.enabled=false", "--commerce.messaging.enabled=false",
            "--spring.jpa.hibernate.ddl-auto=validate"));
        command.addAll(List.of(properties));
        var builder = new ProcessBuilder(command).directory(processLogs.toFile());
        var environment = builder.environment();
        environment.clear();
        environment.put("DB_URL", db.getUrl());
        environment.put("DB_USERNAME", POSTGRES.getUsername());
        environment.put("DB_PASSWORD", POSTGRES.getPassword());
        environment.put("JWT_PUBLIC_KEY", TestKeys.publicKeyLine(TestKeys.CURRENT));
        environment.put("INTERNAL_JWT_SECRET", TestServiceTokens.secretLine(TestServiceTokens.SECRET));
        environment.put("SNOWFLAKE_DATACENTER_ID", "1");
        environment.put("SNOWFLAKE_WORKER_ID", service.equals("order") ? "3" : "4");
        if (service.equals("payment")) {
            environment.put("TOSS_SECRET_KEY", "test_sk_dummyForContextTestsOnly000");
        }
        Path log = processLogs.resolve(service + ".log");
        return new ServiceProcess(builder.redirectErrorStream(true).redirectOutput(log.toFile()).start(), log);
    }

    private static DriverManagerDataSource createDatabase(String service) {
        String database = "refund_" + service;
        new JdbcTemplate(dataSource(POSTGRES.getJdbcUrl())).execute("create database " + database);
        var dataSource = dataSource(POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + database));
        new ResourceDatabasePopulator(new FileSystemResource(System.getProperty("refund.roundtrip." + service + "Ddl"))).execute(dataSource);
        return dataSource;
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void seedOrders(JdbcTemplate jdbc) {
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            values (91001, now(), now(), 1000, 'KRW', 1, now(), 0, 'KRW', 0, 'KRW', false, 1, 0, 'KRW', 'DOMESTIC', 'PAID', 91001, 1000, 'KRW', 0)
            """);
        jdbc.update("""
            insert into orders.claim (id, order_id, request_key, type, status, payment_id, expected_refund_amount,
                expected_refund_currency, attempt_count, failure_code, created_at, updated_at, version)
            select id, 91001, gen_random_uuid(), 'CANCELLATION', status, 91021, 100, 'KRW', 0, failure, now(), now(), 0
              from (values (91011, 'REJECTED', null), (91012, 'REFUND_FAILED', 'REFUND_FAILED'), (91013, 'RESTORATION_FAILED', 'STOCK_FAILURE'),
                           (91014, 'COMPLETED', null), (91015, 'REJECTED', null)) as fixture(id, status, failure)
            """);
    }

    private static void seedLedger(JdbcTemplate jdbc) {
        jdbc.update("""
            insert into payment.payment_cancel (claim_id, payment_id, amount, currency, status, created_at, updated_at, version)
            select claim_id, 91021, 100, 'KRW', status, now(), now(), 0
              from (values (91011, 'EXTERNAL_PG_REFUNDED'), (91012, 'OFF_PG_REFUNDED'), (91013, 'OFF_PG_REFUNDED'),
                           (91014, 'OFF_PG_REFUNDED'), (91015, 'SUCCEEDED')) as fixture(claim_id, status)
            """);
    }

    private static String loopback(int port) {
        return "http://127.0.0.1:" + port;
    }

    private record ServiceProcess(Process process, Path log) implements AutoCloseable {
        String url() {
            return await().atMost(Duration.ofSeconds(90)).until(() -> {
                requireRunning();
                var port = TOMCAT_PORT.matcher(Files.readString(log));
                return port.find() ? loopback(Integer.parseInt(port.group(1))) : null;
            }, url -> url != null);
        }

        void requireRunning() throws IOException {
            if (!process.isAlive()) {
                throw new IllegalStateException(log.getFileName() + " startup failed:\n" + Files.readString(log));
            }
        }

        @Override
        public void close() throws InterruptedException {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        }
    }
}
