package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.OperationsServiceApplication;
import com.commercefoundry.domainlayer.notification.adapter.in.scheduler.ManualRefundAlertScheduler;
import com.commercefoundry.domainlayer.notification.application.model.NotificationPush;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.SchedulingAwareRunnable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@EnabledWithDockerOrOnCi
class ManualRefundAlertRolloutPostgresTest {
    private static final String GATE = "operations.notifications.manual-refund-alert";
    private static final String ORDER_PATH = "/internal/v1/manual-refund-reconciliations/observation";
    private static final String RECIPIENT_PATH = "/internal/v1/admin-notification-recipients";
    private static final String STATE = "operations.manual_refund_alert_state";
    private static final String SOURCE = "MANUAL_REFUND_RECONCILIATION";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Test
    void verifiesOffBeforeDdlScheduledCollectionAndFreshContextsOverTheSameDatabase() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop table " + STATE);

        try (var upstream = new SyntheticUpstream()) {
            try (var off = start(upstream, "none")) {
                assertThat(off.getEnvironment().containsProperty(GATE + ".enabled")).isFalse();
                assertThat(off.getBeansOfType(ManualRefundAlertScheduler.class)).isEmpty();
                assertThat(off.containsBean("manualRefundAlertTaskScheduler")).isFalse();
                assertThat(refundTasks(off)).isEmpty();
                assertThat(jdbc.queryForObject("select to_regclass(?) is null", Boolean.class, STATE)).isTrue();
                assertThat(notificationTitles(jdbc)).isEmpty();
                assertThat(upstream.orderCalls).hasValue(0);
                assertThat(upstream.recipientCalls).hasValue(0);
            }
            try (var connection = dataSource.getConnection()) {
                assertThat(connection.getMetaData().getDatabaseMajorVersion()).isEqualTo(17);
                ScriptUtils.executeSqlScript(connection, new ClassPathResource("ddl/operations-manual-refund-alert-state.sql"));
            }

            try (var active = start(upstream, "validate", "--" + GATE + ".enabled=true", "--" + GATE + ".initial-delay=25ms")) {
                var task = onlyTask(active, Duration.ofMillis(25));
                // The first callback runs through Spring's scheduler without a manual invocation.
                await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                    assertThat(generation(jdbc)).isEqualTo(1);
                    assertThat(jdbc.queryForObject("select lock_until <= clock_timestamp() from operations.shedlock where name = ?",
                        Boolean.class, "operations-manual-refund-alert")).isTrue();
                });
                assertThat(upstream.orderCalls).hasValue(1);
                assertThat(notificationTitles(jdbc)).isEmpty();
                task.cancel(false);

                var pushed = new CompletableFuture<NotificationPush>();
                active.getBean(NotificationPushPort.class).register(7, message -> {
                    try {
                        assertThat(generation(jdbc)).isEqualTo(2);
                        assertThat(jdbc.queryForObject("select recipient_member_id from operations.notification where id = ? and source_type = ?",
                            Long.class, Long.parseLong(message.notificationId()), SOURCE)).isEqualTo(7L);
                        pushed.complete(message);
                    } catch (RuntimeException | AssertionError failure) {
                        pushed.completeExceptionally(failure);
                    }
                });
                upstream.sample.set(new Sample(2, 1));
                task.getTask().getRunnable().run();
                assertThat(generation(jdbc)).isEqualTo(2);
                assertThat(permanentOpen(jdbc)).isTrue();
                assertThat(notificationTitles(jdbc)).singleElement().satisfies(title -> assertThat(title).contains("영구 불일치"));
                assertThat(pushed.get(5, TimeUnit.SECONDS).linkPath()).isEqualTo("/admin/payments/refund-reconciliations");

                upstream.sample.set(null); // HTTP 503 ORDER_064.
                task.getTask().getRunnable().run();
                assertThat(generation(jdbc)).isEqualTo(2);
                assertThat(permanentOpen(jdbc)).isTrue();
                assertThat(notificationTitles(jdbc)).hasSize(1);
            }

            upstream.sample.set(new Sample(2, 0)); // A fresh query does not advance the committed scan generation.
            try (var restarted = start(upstream, "validate", "--" + GATE + ".enabled=true")) {
                var task = onlyTask(restarted, Duration.ofMinutes(1));
                task.cancel(false);
                task.getTask().getRunnable().run();
                assertThat(generation(jdbc)).isEqualTo(2);
                assertThat(permanentOpen(jdbc)).isTrue();

                upstream.sample.set(new Sample(3, 0));
                task.getTask().getRunnable().run();
                assertThat(generation(jdbc)).isEqualTo(3);
                assertThat(permanentOpen(jdbc)).isTrue();
                assertThat(notificationTitles(jdbc)).hasSize(1);

                upstream.sample.set(new Sample(4, 0));
                task.getTask().getRunnable().run();
                assertThat(generation(jdbc)).isEqualTo(4);
                assertThat(permanentOpen(jdbc)).isFalse();
                assertThat(notificationTitles(jdbc)).hasSize(2)
                    .anySatisfy(title -> assertThat(title).contains("영구 불일치", "현재 없습니다"));
            }
            assertThat(upstream.orderCalls).hasValue(6);
            assertThat(upstream.recipientCalls).hasValue(6);
            assertThat(upstream.failures).isEmpty();
        }
    }

    private static ConfigurableApplicationContext start(SyntheticUpstream upstream, String ddlMode, String... overrides) {
        var properties = new ArrayList<>(List.of(
            "--spring.profiles.active=test", "--server.port=0", "--server.address=127.0.0.1",
            "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
            "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.jpa.hibernate.ddl-auto=" + ddlMode,
            "--spring.cloud.openfeign.client.config.manualRefundAlertObservationClient.url=" + upstream.url(),
            "--spring.cloud.openfeign.client.config.notificationRecipientClient.url=" + upstream.url(),
            "--commerce.messaging.enabled=false", "--operations.jobs.worker.enabled=false", "--operations.jobs.planner.enabled=false"
        ));
        properties.addAll(List.of(overrides));
        return new SpringApplicationBuilder(OperationsServiceApplication.class)
            .registerShutdownHook(false)
            .run(properties.toArray(String[]::new));
    }

    private static List<ScheduledTask> refundTasks(ConfigurableApplicationContext context) {
        return context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().stream()
            .filter(scheduled -> scheduled.getTask().getRunnable() instanceof SchedulingAwareRunnable runnable
                && "manualRefundAlertTaskScheduler".equals(runnable.getQualifier()))
            .toList();
    }

    private static ScheduledTask onlyTask(ConfigurableApplicationContext context, Duration initialDelay) {
        var tasks = refundTasks(context);
        assertThat(tasks).hasSize(1);
        var scheduled = tasks.getFirst();
        assertThat(scheduled.getTask()).isInstanceOfSatisfying(FixedDelayTask.class, task -> {
            assertThat(task.getInitialDelayDuration()).isEqualTo(initialDelay);
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(1));
        });
        return scheduled;
    }

    private static Long generation(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select max(last_generation) from " + STATE, Long.class);
    }

    private static Boolean permanentOpen(JdbcTemplate jdbc) {
        return jdbc.queryForObject("select permanent_alert_at is not null from " + STATE + " where id = 1", Boolean.class);
    }

    private static List<String> notificationTitles(JdbcTemplate jdbc) {
        return jdbc.queryForList("select title from operations.notification where source_type = ?", String.class, SOURCE);
    }

    private record Sample(long generation, int permanentCount) {
        String body() {
            String now = Instant.now().truncatedTo(ChronoUnit.MICROS).toString();
            String oldestAt = permanentCount == 0 ? "null" : "\"" + now + "\"";
            return """
                {"dataHeader":{"success":true},"dataBody":{
                    "observedAt":"%s","scanGeneration":%d,
                    "permanentDivergence":{"count":%d,"oldestAt":%s},
                    "restorationFailed":{"count":0,"oldestAt":null},
                    "orderCleanupFailed":{"count":0,"oldestAt":null}}}
                """.formatted(now, generation, permanentCount, oldestAt);
        }
    }

    private static final class SyntheticUpstream implements AutoCloseable {
        private final AtomicReference<Sample> sample = new AtomicReference<>(new Sample(1, 0));
        private final AtomicInteger orderCalls = new AtomicInteger();
        private final AtomicInteger recipientCalls = new AtomicInteger();
        private final ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
        private final HttpServer server;

        SyntheticUpstream() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(ORDER_PATH, this::order);
            server.createContext(RECIPIENT_PATH, this::recipients);
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void order(HttpExchange exchange) throws IOException {
            try (exchange) {
                verifyGet(exchange, "order-service");
                assertThat(exchange.getRequestURI()).isEqualTo(URI.create(ORDER_PATH));
                orderCalls.incrementAndGet();
                var observed = sample.get();
                if (observed == null) {
                    reply(exchange, 503, """
                        {"dataHeader":{"success":false,"resultCode":"ORDER_064"},"dataBody":null}
                        """);
                } else {
                    reply(exchange, 200, observed.body());
                }
            } catch (RuntimeException | AssertionError failure) {
                failures.add(failure);
            }
        }

        private void recipients(HttpExchange exchange) throws IOException {
            try (exchange) {
                verifyGet(exchange, "auth-service");
                assertThat(exchange.getRequestURI().getPath()).isEqualTo(RECIPIENT_PATH);
                assertThat(exchange.getRequestURI().getQuery().split("&"))
                    .containsExactlyInAnyOrder("size=100", "authority=SETTLEMENT_READ");
                recipientCalls.incrementAndGet();
                reply(exchange, 200, """
                    {"dataHeader":{"success":true},"dataBody":{"memberIds":["7"]}}
                    """);
            } catch (RuntimeException | AssertionError failure) {
                failures.add(failure);
            }
        }

        private static void verifyGet(HttpExchange exchange, String audience) {
            assertThat(exchange.getRequestMethod()).isEqualTo("GET");
            var authorization = exchange.getRequestHeaders().getFirst("Authorization");
            assertThat(authorization != null && authorization.startsWith("Bearer ")).isTrue();
            var decoder = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.systemUTC());
            var jwt = decoder.decode(authorization.substring(7));
            assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
            assertThat(jwt.getAudience()).containsExactly(audience);
        }

        private static void reply(HttpExchange exchange, int status, String json) throws IOException {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
