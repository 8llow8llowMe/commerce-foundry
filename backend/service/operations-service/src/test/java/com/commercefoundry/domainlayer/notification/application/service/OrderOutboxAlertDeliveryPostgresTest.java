package com.commercefoundry.domainlayer.notification.application.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.adapter.in.scheduler.OrderOutboxAlertScheduler;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.NotificationEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.OutboxAlertStateRepository;
import com.commercefoundry.domainlayer.notification.application.info.PaymentOutboxObservationInfo;
import com.commercefoundry.domainlayer.notification.application.model.NotificationPush;
import com.commercefoundry.domainlayer.notification.application.model.NotificationStream;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentOutboxAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentOutboxAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.github.tomakehurst.wiremock.WireMockServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "commerce.messaging.enabled=false",
    "operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false",
    "operations.notifications.order-outbox-alert.enabled=true",
    "operations.notifications.order-outbox-alert.collection-enabled=true",
    "operations.notifications.order-outbox-alert.threshold=12s",
    "operations.notifications.order-outbox-alert.suppression=40s",
    "operations.notifications.order-outbox-alert.max-observation-age=9s",
    "operations.notifications.order-outbox-alert.initial-delay=1d",
    "operations.notifications.order-outbox-alert.fixed-delay=1h",
    "operations.notifications.order-outbox-alert.lock-at-most=21s",
    "operations.notifications.order-outbox-alert.stalled-severity=WARNING"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OrderOutboxAlertDeliveryPostgresTest {

    private static final String ORDER_PATH = "/order/internal/v1/outbox-observations/ready";
    private static final String RECIPIENT_PATH = "/auth/internal/v1/admin-notification-recipients";
    private static final String ORDER_ALERT = "ORDER_OUTBOX_ALERT";
    private static final String PAYMENT_ALERT = "PAYMENT_OUTBOX_ALERT";
    private static final Duration AGE = Duration.ofSeconds(9);
    private static final WireMockServer HTTP = startHttp();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired private OrderOutboxAlertScheduler scheduler;
    @Autowired private OutboxAlertStateRepository states;
    @Autowired private NotificationRepository notifications;
    @Autowired private NotificationRepositoryPort notificationPort;
    @Autowired private NotificationPushPort streams;
    @Autowired private NotificationRecipientPort paymentRecipients;
    @Autowired private PaymentOutboxAlertStateProcessor paymentProcessor;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CircuitBreakerRegistry circuits;
    @Autowired @Qualifier("orderOutboxAlertPushExecutor") private ThreadPoolTaskExecutor orderDelivery;
    @MockitoBean private Clock clock;
    @MockitoBean(name = "orderOutboxAlertTicker") private LongSupplier orderTicker;
    @MockitoBean(name = "paymentOutboxAlertTicker") private LongSupplier paymentTicker;
    @MockitoBean private PaymentOutboxAlertPushPort paymentPush;

    private final ConcurrentLinkedQueue<Delivery> delivered = new ConcurrentLinkedQueue<>();
    private Instant start;
    private NotificationStream firstStream;
    private NotificationStream secondStream;

    @DynamicPropertySource
    static void urls(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.orderOutboxObservationClient.url", () -> HTTP.baseUrl() + "/order");
        registry.add("spring.cloud.openfeign.client.config.notificationRecipientClient.url", () -> HTTP.baseUrl() + "/auth");
    }

    @BeforeEach
    void setUp() {
        HTTP.resetAll();
        circuits.circuitBreaker("order-outbox-observation").reset();
        circuits.circuitBreaker("order-outbox-recipients").reset();
        circuits.circuitBreaker("auth-service").reset();
        notifications.deleteAll();
        states.deleteAll();
        start = Instant.now().truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        when(paymentTicker.getAsLong()).thenReturn(0L);
        recipients("[\"7\",\"8\"]");
        firstStream = stream(7L);
        secondStream = stream(8L);
        streams.register(7L, firstStream);
        streams.register(8L, secondStream);
    }

    @AfterEach
    void removeStreams() {
        streams.unregister(7L, firstStream);
        streams.unregister(8L, secondStream);
    }

    @AfterAll
    static void closeHttp() {
        HTTP.stop();
    }

    @Test
    void authenticatedScopedCollectionCommitsDespiteCallerRollbackAndDeliversFromCommittedRows() throws Exception {
        respond(start, 1, start.minusSeconds(12));
        prepareCollection(start.plus(AGE), AGE.toNanos());
        new TransactionTemplate(transactions).executeWithoutResult(outer -> {
            scheduler.observe();
            outer.setRollbackOnly();
        });
        drainDelivery();

        assertThat(orderState().state().status()).isEqualTo(OutboxAlertState.Status.ACTIVE);
        assertThat(orderState().state().lastObservedAt()).isEqualTo(start);
        assertThat(rows(ORDER_ALERT)).extracting(NotificationEntity::getRecipientMemberId).containsExactlyInAnyOrder(7L, 8L);
        assertThat(delivered).hasSize(2).allSatisfy(event -> {
            assertThat(event.visibleAtDelivery()).isTrue();
            assertThat(event.message().severity()).isEqualTo(NotificationSeverity.WARNING.toMetadata());
        });
        assertThat(delivered).extracting(Delivery::recipient).containsExactlyInAnyOrder(7L, 8L);
        assertAudience(RECIPIENT_PATH, "auth-service");
        assertAudience(ORDER_PATH, "order-service");
        HTTP.verify(1, getRequestedFor(urlPathEqualTo(RECIPIENT_PATH)).withQueryParam("authority", equalTo("ORDER_READ")));
    }

    @Test
    void httpFailureStaleReplayAndSuppressionPreserveOrderAndPaymentIndependence() throws Exception {
        paymentProcessor.accept(new PaymentOutboxObservationInfo(start, 1, start.minusSeconds(300)),
            List.of(7L), start, start, 0);
        var initialPayment = sourceState(OutboxAlertStatePort.PAYMENT);

        respond(start, 1, start.minusSeconds(12));
        collectAt(start.plusSeconds(1), 0);
        drainDelivery();
        var first = orderState();

        HTTP.stubFor(get(urlEqualTo(ORDER_PATH)).willReturn(aResponse().withStatus(503)));
        HTTP.resetRequests();
        collectAt(start.plusSeconds(2), 0);
        HTTP.verify(1, getRequestedFor(urlEqualTo(ORDER_PATH)));
        assertThat(orderState()).isEqualTo(first);

        respond(start, 0, null);
        collectAt(start.plusSeconds(2), 0);
        respond(start.minusSeconds(1), 0, null);
        collectAt(start.plusSeconds(2), 0);
        respond(start.plusSeconds(1), 0, null);
        collectAt(start.plusSeconds(11), 0);
        respond(start.plusSeconds(12), 0, null);
        collectAt(start.plusSeconds(11), 0);
        respond(start.plusSeconds(12), 0, null);
        collectAt(start.plusSeconds(12), AGE.toNanos() + 1);
        assertThat(orderState()).isEqualTo(first);

        Instant suppressionEnd = start.plusSeconds(41);
        respond(suppressionEnd.minusNanos(1000), 1, start.minusSeconds(12));
        collectAt(suppressionEnd.minusNanos(1000), 0);
        assertThat(orderState().state().lastObservedAt()).isEqualTo(suppressionEnd.minusNanos(1000));
        assertThat(rows(ORDER_ALERT)).hasSize(2);
        respond(suppressionEnd, 1, start.minusSeconds(12));
        collectAt(suppressionEnd, 0);

        Instant recovered = suppressionEnd.plusSeconds(1);
        respond(recovered, 0, null);
        collectAt(recovered, 0);
        collectAt(recovered.plusSeconds(1), 0);
        drainDelivery();
        assertThat(orderState().state().status()).isEqualTo(OutboxAlertState.Status.NORMAL);
        assertThat(rows(ORDER_ALERT)).hasSize(6).filteredOn(row -> row.getSeverity() == NotificationSeverity.INFO)
            .extracting(NotificationEntity::getRecipientMemberId).containsExactlyInAnyOrder(7L, 8L);
        assertThat(delivered).hasSize(6).allSatisfy(event -> assertThat(event.visibleAtDelivery()).isTrue());
        assertThat(sourceState(OutboxAlertStatePort.PAYMENT)).isEqualTo(initialPayment);
        assertThat(rows(PAYMENT_ALERT)).hasSize(1);

        when(clock.instant()).thenReturn(recovered);
        paymentProcessor.accept(new PaymentOutboxObservationInfo(recovered, 0, null), List.of(7L), recovered, recovered, 0);
        assertThat(rows(PAYMENT_ALERT)).hasSize(2);
        assertThat(rows(ORDER_ALERT)).hasSize(6);
    }

    @Test
    void failedCommitRollsBackWholeBatchAndNextCollectionRereadsAndDelivers() throws Exception {
        Instant opening = start.plusSeconds(1);
        respond(start, 0, null);
        collectAt(start, 0);
        var before = orderState();

        // A deferred unique constraint fails at commit, after both rows have been flushed.
        jdbc.execute("""
            alter table operations.notification add constraint uk_notification_order_commit_probe
                unique (recipient_member_id, source_type, title) deferrable initially deferred
            """);
        try {
            notificationPort.insert(Notification.create(11L, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING,
                "주문 서비스의 이벤트 발행이 지연되고 있습니다.", null, 8L, ORDER_ALERT, 11L)));
            respond(opening, 1, start.minusSeconds(12));
            collectAt(opening, 0);
            drainDelivery();

            assertThat(orderState()).isEqualTo(before);
            assertThat(rows(ORDER_ALERT)).extracting(NotificationEntity::getId).containsExactly(11L);
            assertThat(delivered).isEmpty();
        } finally {
            jdbc.execute("alter table operations.notification drop constraint uk_notification_order_commit_probe");
        }

        notifications.deleteById(11L);
        HTTP.resetRequests();
        collectAt(opening, 0);
        drainDelivery();
        HTTP.verify(1, getRequestedFor(urlEqualTo(ORDER_PATH)));
        assertThat(orderState().state().status()).isEqualTo(OutboxAlertState.Status.ACTIVE);
        assertThat(rows(ORDER_ALERT)).hasSize(2);
        assertThat(delivered).hasSize(2).allSatisfy(event -> assertThat(event.visibleAtDelivery()).isTrue());
    }

    @Test
    void absentOrFailedAuthorizedRecipientPageStopsBeforeReadingOrder() throws Exception {
        respond(start, 1, start.minusSeconds(12));
        recipients("[]");
        collectAt(start, 0);
        HTTP.stubFor(get(urlPathEqualTo(RECIPIENT_PATH)).withQueryParam("authority", equalTo("ORDER_READ"))
            .willReturn(aResponse().withStatus(503)));
        collectAt(start, 0);
        var orderCircuit = circuits.circuitBreaker("order-outbox-recipients");
        assertThat(orderCircuit.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
        assertThat(circuits.circuitBreaker("auth-service").getMetrics().getNumberOfFailedCalls()).isZero();
        orderCircuit.transitionToOpenState();
        collectAt(start, 0);

        HTTP.stubFor(get(urlPathEqualTo(RECIPIENT_PATH)).withQueryParam("authority", absent()).willReturn(okJson("""
            {"dataHeader":{"success":true},"dataBody":{"memberIds":["7"]}}
            """)));
        assertThat(paymentRecipients.findAllActiveAdminIds()).containsExactly(7L);
        drainDelivery();

        HTTP.verify(0, getRequestedFor(urlEqualTo(ORDER_PATH)));
        HTTP.verify(2, getRequestedFor(urlPathEqualTo(RECIPIENT_PATH)).withQueryParam("authority", equalTo("ORDER_READ")));
        assertThat(states.findById(OutboxAlertStatePort.ORDER)).isEmpty();
        assertThat(notifications.count()).isZero();
        assertThat(delivered).isEmpty();
    }

    private void collectAt(Instant now, long elapsedNanos) {
        prepareCollection(now, elapsedNanos);
        scheduler.observe();
    }

    private void prepareCollection(Instant now, long elapsedNanos) {
        // Preserve the row because the JDBC lock provider remembers inserted names.
        jdbc.update("update operations.shedlock set lock_until = '2000-01-01 00:00:00' where name = 'operations-order-outbox-alert'");
        when(clock.instant()).thenReturn(now);
        when(orderTicker.getAsLong()).thenReturn(0L, elapsedNanos);
    }

    private void recipients(String ids) {
        HTTP.stubFor(get(urlPathEqualTo(RECIPIENT_PATH)).withQueryParam("authority", equalTo("ORDER_READ"))
            .withQueryParam("size", equalTo("100")).willReturn(okJson("""
                {"dataHeader":{"success":true},"dataBody":{"memberIds":%s}}
                """.formatted(ids))));
    }

    private void respond(Instant observed, long count, Instant oldest) {
        String oldestJson = oldest == null ? "null" : "\"" + oldest + "\"";
        HTTP.stubFor(get(urlEqualTo(ORDER_PATH)).willReturn(okJson("""
            {"dataHeader":{"success":true},"dataBody":{"observedAt":"%s","readyUnpublishedCount":%d,"oldestReadyAvailableAt":%s}}
            """.formatted(observed, count, oldestJson))));
    }

    private NotificationStream stream(long recipient) {
        return message -> delivered.add(new Delivery(recipient, message, notifications.existsById(Long.parseLong(message.notificationId()))));
    }

    private void drainDelivery() throws Exception {
        orderDelivery.submit(() -> { }).get(10, TimeUnit.SECONDS);
    }

    private StateVersion orderState() {
        return sourceState(OutboxAlertStatePort.ORDER);
    }

    private StateVersion sourceState(String source) {
        var row = states.findById(source).orElseThrow();
        return new StateVersion(row.toDomain(), row.getVersion());
    }

    private List<NotificationEntity> rows(String sourceType) {
        return notifications.findAll().stream().filter(row -> sourceType.equals(row.getSourceType())).toList();
    }

    private static void assertAudience(String path, String audience) {
        var requests = HTTP.findAll(getRequestedFor(urlPathEqualTo(path)));
        assertThat(requests).isNotEmpty().allSatisfy(request -> {
            String header = request.getHeader("Authorization");
            assertThat(header).startsWith("Bearer ");
            var jwt = InternalTokenDecoderFactory.create(TestServiceTokens.properties(audience), Clock.systemUTC()).decode(header.substring(7));
            assertThat(jwt.getAudience()).containsExactly(audience);
            assertThat(jwt.getClaimAsString("iss")).isEqualTo("operations-service");
        });
    }

    private static WireMockServer startHttp() {
        var server = new WireMockServer(wireMockConfig().dynamicPort());
        server.start();
        return server;
    }

    private record StateVersion(OutboxAlertState state, long version) { }

    private record Delivery(long recipient, NotificationPush message, boolean visibleAtDelivery) { }
}
