package com.commercefoundry.domainlayer.campaign;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;


@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=true",
    "commerce.messaging.namespace=restock.test",
    "commerce.messaging.outbox.relay.interval=50ms",
    "operations.marketing-delivery.enabled=true",
    "operations.marketing-delivery.zone=UTC"
})
@ActiveProfiles("test")
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers", topics = {
    RestockDeliveryRoundtripPostgresTest.PRODUCT_TOPIC, RestockDeliveryRoundtripPostgresTest.PRODUCT_TOPIC + ".dlt",
    "restock.test.order.marketing-trigger", "restock.test.order.marketing-trigger.dlt",
    "restock.test.operations.job-run", "restock.test.operations.job-run.dlt"
})
class RestockDeliveryRoundtripPostgresTest {

    static final String PRODUCT_TOPIC = "restock.test.product.marketing-trigger";
    private static final String TRIGGER_GROUP = "restock.test.operations.marketing-trigger";
    private static final TopicPartition PRODUCT_PARTITION = new TopicPartition(PRODUCT_TOPIC, 0);
    private static final TopicPartition PRODUCT_DLT = new TopicPartition(PRODUCT_TOPIC + ".dlt", 0);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String AGREED_MEMBER = "9007199254740993";
    private static final String DENIED_MEMBER = "9007199254740994";
    private static final String AGREED_SUBJECT = "sku:101:s:201";
    private static final AtomicInteger AGREED_QUERIES = new AtomicInteger();
    private static final AtomicInteger DENIED_QUERIES = new AtomicInteger();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JwtDecoder AUTH_TOKENS = InternalTokenDecoderFactory.create(TestServiceTokens.properties("auth-service"), Clock.systemUTC());
    private static final HttpServer AUTH = startAuth();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES =
        new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private EventEnvelopeCodec codec;
    @Autowired private KafkaTemplate<String, String> kafka;
    @Autowired private EmbeddedKafkaBroker broker;
    @Autowired private KafkaListenerEndpointRegistry listeners;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MeterRegistry metrics;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.campaignConsentClient.url", () -> "http://127.0.0.1:" + AUTH.getAddress().getPort());
        // 브로커와 워커는 시스템 시간을 사용한다. 야간 창은 테스트 실행 시각에서 멀리 둔다.
        LocalTime quietStart = LocalTime.now(ZoneOffset.UTC).plusHours(12).withSecond(0).withNano(0);
        registry.add("operations.marketing-delivery.quiet-start", quietStart::toString);
        registry.add("operations.marketing-delivery.quiet-end", () -> quietStart.plusHours(1).toString());
    }

    @AfterAll
    static void stopAuth() {
        AUTH.stop(0);
    }

    @Test
    void restockRedeliveryKeepsOneReservationAndDeniedConsentCreatesNone() throws Exception {
        ContainerTestUtils.waitForAssignment(listeners.getListenerContainer("marketing-trigger"), 2);
        String agreedEvent = restockEnvelope(AGREED_MEMBER, AGREED_SUBJECT);

        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            send(AGREED_MEMBER, agreedEvent);
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(marketingJobStatuses()).containsExactly("SUCCEEDED"));

            // 완료된 예약에도 동일 Kafka 값(같은 eventId)을 재전달한다.
            send(AGREED_MEMBER, agreedEvent);
            send(AGREED_MEMBER, restockEnvelope(AGREED_MEMBER, AGREED_SUBJECT));
            long deniedOffset = send(DENIED_MEMBER, restockEnvelope(DENIED_MEMBER, "sku:101:s:202"));
            await().atMost(TIMEOUT).untilAsserted(() -> {
                var offsets = admin.listConsumerGroupOffsets(TRIGGER_GROUP).partitionsToOffsetAndMetadata().get(5, SECONDS);
                assertThat(offsets).containsKey(PRODUCT_PARTITION);
                assertThat(offsets.get(PRODUCT_PARTITION).offset()).isEqualTo(deniedOffset + 1);
            });
            assertThat(admin.listOffsets(Map.of(PRODUCT_DLT, OffsetSpec.latest())).all().get(5, SECONDS).get(PRODUCT_DLT).offset()).isZero();
        }

        assertThat(jdbc.queryForList("select id, member_id, scenario, subject_key, status from operations.marketing_delivery"))
            .singleElement().satisfies(row -> {
                assertThat(row).containsEntry("member_id", Long.valueOf(AGREED_MEMBER))
                    .containsEntry("scenario", "RESTOCK")
                    .containsEntry("subject_key", AGREED_SUBJECT)
                    .containsEntry("status", "STUB_ACCEPTED");
                assertThat(jdbc.queryForList("select dedup_key from operations.job where type = 'MARKETING_DELIVERY'", String.class))
                    .containsExactly("marketing-delivery:" + row.get("id"));
            });
        assertThat(marketingJobStatuses()).containsExactly("SUCCEEDED");
        assertThat(AGREED_QUERIES.get()).as("예약 전 및 실행 직전 동의 확인").isEqualTo(2);
        assertThat(DENIED_QUERIES.get()).as("동의 거부 응답을 받은 트리거").isEqualTo(1);
        assertThat(metrics.get("marketing.delivery.stub.accepted").tag("scenario", "RESTOCK").counter().count()).isEqualTo(1);
    }

    private String restockEnvelope(String memberId, String subjectKey) {
        // Product RestockTriggerFlowIntegrationTest가 확인하는 v1 outbox 계약이다.
        Instant occurredAt = Instant.now();
        return codec.encode(new EventEnvelope(UUID.randomUUID(), "marketing-trigger", 1, occurredAt, "product", "restock-alert", memberId,
            codec.toTree(Map.of("scenario", "RESTOCK", "memberId", memberId, "subjectKey", subjectKey, "occurredAt", occurredAt))));
    }

    private long send(String memberId, String message) throws Exception {
        return kafka.send(PRODUCT_TOPIC, memberId, message).get(10, SECONDS).getRecordMetadata().offset();
    }

    private List<String> marketingJobStatuses() {
        return jdbc.queryForList("select status from operations.job where type = 'MARKETING_DELIVERY'", String.class);
    }

    private static HttpServer startAuth() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/marketing-consents/query", exchange -> {
                try (exchange) {
                    if (!isOperationsServiceToken(exchange.getRequestHeaders().getFirst("Authorization"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    var members = JSON.readTree(exchange.getRequestBody()).path("memberIds");
                    var memberId = members.path(0);
                    String member = memberId.isIntegralNumber() ? memberId.asString() : "";
                    boolean agreed = member.equals(AGREED_MEMBER);
                    boolean denied = member.equals(DENIED_MEMBER);
                    if (!exchange.getRequestMethod().equals("POST") || !exchange.getRequestURI().getPath().equals("/internal/v1/marketing-consents/query")
                        || !members.isArray() || members.size() != 1 || (!agreed && !denied)) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    (agreed ? AGREED_QUERIES : DENIED_QUERIES).incrementAndGet();
                    String response = """
                        {"dataHeader":{"success":true},"dataBody":{"members":[{"memberId":"%s","marketingAgreed":%s}]}}
                        """.formatted(agreed ? AGREED_MEMBER : DENIED_MEMBER, agreed);
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static boolean isOperationsServiceToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        try {
            return "operations-service".equals(AUTH_TOKENS.decode(authorization.substring("Bearer ".length())).getClaimAsString("iss"));
        } catch (JwtException exception) {
            return false;
        }
    }
}
