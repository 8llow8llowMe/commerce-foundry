package com.commercefoundry.domainlayer.campaign;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.campaign.adapter.in.admin.dto.response.MarketingCampaignAdminResponses.Detail;
import com.commercefoundry.domainlayer.campaign.adapter.out.sender.StubMarketingMessageSenderAdapter;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingCampaignCommands;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution.ExecutionStatus;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingCampaignAdminUseCase;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingDeliveryHistoryUseCase;
import com.commercefoundry.domainlayer.campaign.application.port.out.MarketingDeliveryRepositoryPort;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingChannelResult;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.domainlayer.job.adapter.in.admin.dto.response.JobAdminResponse;
import com.commercefoundry.domainlayer.job.application.port.in.JobAdminUseCase;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.global.messaging.JobRunMessage;
import com.commercefoundry.global.properties.MarketingDeliveryProperties;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.security.internal.InternalTokenDecoderFactory;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.ContainerTestUtils;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;


@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "commerce.messaging.enabled=true",
    "commerce.messaging.namespace=" + MarketingDeliveryRoundtripPostgresTest.NAMESPACE,
    "commerce.messaging.outbox.relay.interval=50ms",
    "operations.marketing-delivery.enabled=true",
    "operations.marketing-delivery.zone=UTC",
    "spring.cloud.openfeign.client.config.campaignConsentClient.read-timeout=40000",
    "operations.jobs.worker.default-lease=45s",
    "operations.jobs.worker.default-max-run-duration=45s"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers
@EnabledWithDockerOrOnCi
@EmbeddedKafka(partitions = 1, bootstrapServersProperty = "spring.kafka.bootstrap-servers", topics = {
    MarketingDeliveryRoundtripPostgresTest.PRODUCT_TOPIC, MarketingDeliveryRoundtripPostgresTest.PRODUCT_TOPIC + ".dlt",
    MarketingDeliveryRoundtripPostgresTest.ORDER_TOPIC, MarketingDeliveryRoundtripPostgresTest.ORDER_TOPIC + ".dlt",
    MarketingDeliveryRoundtripPostgresTest.JOB_TOPIC, MarketingDeliveryRoundtripPostgresTest.JOB_TOPIC + ".dlt"
})
class MarketingDeliveryRoundtripPostgresTest {

    static final String NAMESPACE = "marketing-roundtrip.test";
    static final String ORDER_TOPIC = NAMESPACE + ".order.marketing-trigger";
    static final String PRODUCT_TOPIC = NAMESPACE + ".product.marketing-trigger";
    static final String JOB_TOPIC = NAMESPACE + ".operations.job-run";
    private static final String TRIGGER_GROUP = NAMESPACE + ".operations.marketing-trigger";
    private static final TopicPartition ORDER_PARTITION = new TopicPartition(ORDER_TOPIC, 0);
    private static final TopicPartition PRODUCT_PARTITION = new TopicPartition(PRODUCT_TOPIC, 0);
    private static final TopicPartition PRODUCT_DLT = new TopicPartition(PRODUCT_TOPIC + ".dlt", 0);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String AGREED_MEMBER = "9007199254740993";
    private static final String DENIED_MEMBER = "9007199254740994";
    private static final String UNKNOWN_ERROR = "MARKETING_CHANNEL_OUTCOME_UNKNOWN";
    private static final String UNKNOWN_NOTICE = "작업 실행에서 마케팅 채널의 처리 결과를 확인하지 못했습니다.";
    private static final String AGREED_SUBJECT = "sku:101:s:201";
    private static final Map<String, ConsentStub> CONSENTS = new ConcurrentHashMap<>();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final JwtDecoder AUTH_TOKENS = InternalTokenDecoderFactory.create(TestServiceTokens.properties("auth-service"), Clock.systemUTC());
    private static final JwtDecoder ORDER_TOKENS = InternalTokenDecoderFactory.create(TestServiceTokens.properties("order-service"), Clock.systemUTC());
    /** 장바구니 회차 UUID → order-service 판정. 없는 회차는 400 이다. */
    private static final Map<String, Boolean> CART_GENERATIONS = new ConcurrentHashMap<>();
    /** 받은 회차 판정 요청 본문({@code memberId}/{@code expectedGeneration}). */
    private static final List<String> CART_REQUESTS = new CopyOnWriteArrayList<>();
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
    @Autowired private MockMvcTester mvc;
    @Autowired private MeterRegistry metrics;
    @Autowired private CircuitBreakerRegistry circuits;
    @Autowired private MarketingDeliveryRepositoryPort deliveries;
    @Autowired private MarketingCampaignAdminUseCase campaigns;
    @Autowired private MarketingDeliveryHistoryUseCase history;
    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobAdminUseCase jobAdmin;
    @Autowired private MarketingDeliveryJobProcessor marketingHandler;
    @Autowired private MarketingDeliveryProperties marketingProperties;
    @MockitoSpyBean private StubMarketingMessageSenderAdapter sender;

    private Detail activeCampaign;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.campaignConsentClient.url", () -> "http://127.0.0.1:" + AUTH.getAddress().getPort());
        // 같은 스텁 서버가 order-service 의 장바구니 회차 판정도 흉내 낸다.
        registry.add("spring.cloud.openfeign.client.config.cartAbandonmentEligibilityClient.url", () -> "http://127.0.0.1:" + AUTH.getAddress().getPort());
        // 브로커와 워커는 시스템 시간을 사용한다. 야간 창은 테스트 실행 시각에서 멀리 둔다.
        LocalTime quietStart = LocalTime.now(ZoneOffset.UTC).plusHours(12).withSecond(0).withNano(0);
        registry.add("operations.marketing-delivery.quiet-start", quietStart::toString);
        registry.add("operations.marketing-delivery.quiet-end", () -> quietStart.plusHours(1).toString());
    }

    @AfterAll
    static void stopAuth() {
        AUTH.stop(0);
    }

    @BeforeEach
    void resetConsentCircuit() {
        circuits.circuitBreaker("auth-service").reset();
    }

    @AfterEach
    void restoreWorkerAndCampaign() {
        worker().resume();
        if (activeCampaign != null) {
            endCampaign(activeCampaign);
        }
    }

    @Test
    void restockRedeliveryKeepsOneReservationAndDeniedConsentCreatesNone() throws Exception {
        ContainerTestUtils.waitForAssignment(listeners.getListenerContainer("marketing-trigger"), 2);
        ConsentStub agreed = consentFor(AGREED_MEMBER, ConsentReply.AGREED);
        ConsentStub denied = consentFor(DENIED_MEMBER, ConsentReply.DENIED);
        double stubCountBefore = stubAcceptances(MarketingScenario.RESTOCK);
        long jobCountBefore = marketingJobCount();
        String agreedEvent = restockEnvelope(AGREED_MEMBER, AGREED_SUBJECT);

        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            send(PRODUCT_TOPIC, AGREED_MEMBER, agreedEvent);
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(marketingJobStatuses(AGREED_MEMBER, AGREED_SUBJECT)).containsExactly("SUCCEEDED"));

            // 완료된 예약에도 동일 Kafka 값(같은 eventId)을 재전달한다.
            send(PRODUCT_TOPIC, AGREED_MEMBER, agreedEvent);
            send(PRODUCT_TOPIC, AGREED_MEMBER, restockEnvelope(AGREED_MEMBER, AGREED_SUBJECT));
            long deniedOffset = send(PRODUCT_TOPIC, DENIED_MEMBER, restockEnvelope(DENIED_MEMBER, "sku:101:s:202"));
            awaitCommitted(admin, TRIGGER_GROUP, PRODUCT_PARTITION, deniedOffset);
            assertThat(admin.listOffsets(Map.of(PRODUCT_DLT, OffsetSpec.latest())).all().get(5, SECONDS).get(PRODUCT_DLT).offset()).isZero();
        }

        assertThat(jdbc.queryForList("""
            select member_id, scenario, subject_key, status from operations.marketing_delivery where member_id in (?, ?)
            """, Long.valueOf(AGREED_MEMBER), Long.valueOf(DENIED_MEMBER)))
            .singleElement().satisfies(row -> {
                assertThat(row).containsEntry("member_id", Long.valueOf(AGREED_MEMBER))
                    .containsEntry("scenario", "RESTOCK")
                    .containsEntry("subject_key", AGREED_SUBJECT)
                    .containsEntry("status", "STUB_ACCEPTED");
            });
        assertThat(marketingJobStatuses(AGREED_MEMBER, AGREED_SUBJECT)).containsExactly("SUCCEEDED");
        assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
        assertThat(agreed.requests.get()).as("예약 전 및 실행 직전 동의 확인").isEqualTo(2);
        assertThat(denied.requests.get()).as("동의 거부 응답을 받은 트리거").isEqualTo(1);
        assertThat(stubAcceptances(MarketingScenario.RESTOCK)).isEqualTo(stubCountBefore + 1);
    }

    @Test
    void abandonedCartIntakeDeduplicatesAnEpisodeAndDoesNotReopenAWithdrawnReservation() throws Exception {
        String member = "9007199254741001";
        String deniedMember = "9007199254741002";
        String firstEpisode = "cart:77704287-1c4a-4915-8937-f08600ba883f";
        String secondEpisode = "cart:03b21600-2305-4706-a885-dcabd853e89a";
        var scenario = MarketingScenario.ABANDONED_CART;
        CART_REQUESTS.clear();
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        ConsentStub denied = consentFor(deniedMember, ConsentReply.DENIED);
        double stubCountBefore = stubAcceptances(scenario);
        long jobCountBefore = marketingJobCount();
        String original = abandonedCartEnvelope(member, firstEpisode);

        ContainerTestUtils.waitForAssignment(listeners.getListenerContainer("marketing-trigger"), 2);
        ContainerTestUtils.waitForAssignment(worker(), 1);
        pauseWorker();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            send(ORDER_TOPIC, member, original);
            send(ORDER_TOPIC, member, original);
            send(ORDER_TOPIC, member, abandonedCartEnvelope(member, firstEpisode));
            long deniedOffset = send(ORDER_TOPIC, deniedMember, abandonedCartEnvelope(deniedMember, firstEpisode));
            awaitCommitted(admin, TRIGGER_GROUP, ORDER_PARTITION, deniedOffset);

            Reservation first = awaitReservation(scenario, member, firstEpisode);
            assertThat(deliveries.findByKey(scenario, Long.parseLong(deniedMember), firstEpisode)).isEmpty();
            assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
            assertThat(jobSignals(first.jobId())).singleElement().satisfies(signal ->
                assertThat(codec.payload(codec.decode(signal), JobRunMessage.class).attempt()).isZero());
            assertThat(consent.requests.get()).isEqualTo(1);
            assertThat(denied.requests.get()).isEqualTo(1);
            assertThat(stubAcceptances(scenario)).isEqualTo(stubCountBefore);

            consent.respondWith(ConsentReply.DENIED);
            worker().resume();
            awaitCompletion(first, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, 1);
            var withdrawn = deliveries.findById(first.deliveryId()).orElseThrow();
            assertThat(consent.requests.get()).isEqualTo(2);
            assertThat(stubAcceptances(scenario)).isEqualTo(stubCountBefore);

            consent.respondWith(ConsentReply.AGREED);
            long replayOffset = send(ORDER_TOPIC, member, original);
            awaitCommitted(admin, TRIGGER_GROUP, ORDER_PARTITION, replayOffset);
            replayJobSignals(first.jobId(), jobSignals(first.jobId()));
            assertThat(deliveries.findById(first.deliveryId())).contains(withdrawn);
            assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
            assertThat(consent.requests.get()).isEqualTo(2);
            assertThat(stubAcceptances(scenario)).isEqualTo(stubCountBefore);

            // 같은 회원의 새 회차는 별도의 예약이 된다. 철회로 멈춘 첫 회차는 장바구니를 묻지 않았다.
            assertThat(CART_REQUESTS).isEmpty();
            CART_GENERATIONS.put(secondEpisode.substring("cart:".length()), true);
            long secondOffset = send(ORDER_TOPIC, member, abandonedCartEnvelope(member, secondEpisode));
            awaitCommitted(admin, TRIGGER_GROUP, ORDER_PARTITION, secondOffset);
            await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(marketingJobStatuses(member, secondEpisode)).containsExactly("SUCCEEDED"));
            assertThat(deliveries.findByKey(scenario, Long.parseLong(member), secondEpisode)).hasValueSatisfying(delivery -> {
                assertThat(delivery.id()).isNotEqualTo(first.deliveryId());
                assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.STUB_ACCEPTED);
            });
            assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 2);
            assertThat(consent.requests.get()).isEqualTo(4);
            assertThat(stubAcceptances(scenario)).isEqualTo(stubCountBefore + 1);
            assertThat(CART_REQUESTS).containsExactly(member + "/" + secondEpisode.substring("cart:".length()));

            // 발송 직전 order-service 가 회차 무효(주문 전환 · 교체 · 빈 장바구니)를 알리면 동의가 있어도 보내지 않고 멈춘다.
            String thirdEpisode = "cart:b4c1d2e3-f405-4a6b-8c7d-9e0f1a2b3c4d";
            CART_GENERATIONS.put(thirdEpisode.substring("cart:".length()), false);
            long thirdOffset = send(ORDER_TOPIC, member, abandonedCartEnvelope(member, thirdEpisode));
            awaitCommitted(admin, TRIGGER_GROUP, ORDER_PARTITION, thirdOffset);
            await().atMost(TIMEOUT).untilAsserted(() ->
                assertThat(marketingJobStatuses(member, thirdEpisode)).containsExactly("SUCCEEDED"));
            assertThat(deliveries.findByKey(scenario, Long.parseLong(member), thirdEpisode)).hasValueSatisfying(delivery -> {
                assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SKIPPED_CART_INACTIVE);
                assertThat(delivery.finishedAt()).isNotNull();
            });
            assertThat(CART_REQUESTS).hasSize(2).last().isEqualTo(member + "/" + thirdEpisode.substring("cart:".length()));
            assertThat(stubAcceptances(scenario)).isEqualTo(stubCountBefore + 1);
            var orderDlt = new TopicPartition(ORDER_TOPIC + ".dlt", 0);
            assertThat(admin.listOffsets(Map.of(orderDlt, OffsetSpec.latest())).all().get(5, SECONDS).get(orderDlt).offset()).isZero();
        }
    }

    @Test
    void revokedConsentAfterReservationSkipsDelivery() throws Exception {
        String member = "9007199254740995";
        String subject = "sku:101:s:203";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        double stubCountBefore = stubAcceptances(MarketingScenario.RESTOCK);
        long jobCountBefore = marketingJobCount();

        Reservation reservation = reserveWithPausedWorker(member, subject);
        assertThat(consent.requests.get()).isEqualTo(1);
        consent.respondWith(ConsentReply.DENIED);
        worker().resume();

        awaitCompletion(reservation, MarketingDeliveryStatus.SKIPPED_NO_CONSENT, 1);
        assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
        assertThat(consent.requests.get()).isEqualTo(2);
        assertThat(stubAcceptances(MarketingScenario.RESTOCK)).isEqualTo(stubCountBefore);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unavailableConsentRetriesSameJobAndUsesLatestDecision(boolean stillAgreed) throws Exception {
        String member = stillAgreed ? "9007199254740996" : "9007199254740997";
        String subject = stillAgreed ? "sku:101:s:204" : "sku:101:s:205";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        double stubCountBefore = stubAcceptances(MarketingScenario.RESTOCK);
        long jobCountBefore = marketingJobCount();
        Instant from = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        Reservation reservation = reserveWithPausedWorker(member, subject);
        var historyQuery = new MarketingDeliveryHistoryQuery(from, from.plus(Duration.ofMinutes(10)), null, null, 100);
        MarketingDelivery scheduled = deliveries.findById(reservation.deliveryId()).orElseThrow();
        Item scheduledItem = historyItemWithExecution(historyQuery, reservation, ExecutionStatus.QUEUED);
        assertThat(scheduledItem.status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
        assertThat(scheduledItem.finishedAt()).isNull();
        assertThat(consent.requests.get()).isEqualTo(1);

        CompletableFuture<ConsentReply> firstExecutionResponse = consent.holdResponse();
        worker().resume();
        try {
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(consent.requests.get()).isEqualTo(2));
            // 첫 실행의 HTTP 응답을 보류한 사이 소비자를 멈춰 재시도의 QUEUED 상태를 관측한다.
            pauseWorker();
            assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.RUNNING)).isEqualTo(scheduledItem);
        } finally {
            firstExecutionResponse.complete(ConsentReply.UNAVAILABLE);
        }

        Job waiting = awaitJob(reservation, JobStatus.QUEUED, 1, "MARKETING_CONSENT_UNAVAILABLE");
        assertThat(waiting.finishedAt()).isNull();
        assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.RETRY_WAITING)).isEqualTo(scheduledItem);
        assertThat(stubAcceptances(MarketingScenario.RESTOCK)).isEqualTo(stubCountBefore);

        List<String> signals = jobSignals(reservation.jobId());
        assertJobSignalAttempts(reservation, signals, 0, 1);

        CompletableFuture<ConsentReply> retryResponse = consent.holdResponse();
        worker().resume();
        Instant retryResponseReleasedAt;
        try {
            await().atMost(TIMEOUT).untilAsserted(() -> assertThat(consent.requests.get()).isEqualTo(3));
            retryResponseReleasedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        } finally {
            retryResponse.complete(stillAgreed ? ConsentReply.AGREED : ConsentReply.DENIED);
        }
        MarketingDeliveryStatus finalStatus = stillAgreed ? MarketingDeliveryStatus.STUB_ACCEPTED : MarketingDeliveryStatus.SKIPPED_NO_CONSENT;
        awaitCompletion(reservation, finalStatus, 2);
        Job finishedJob = jobs.findById(reservation.jobId()).orElseThrow();
        MarketingDelivery receipt = deliveries.findById(reservation.deliveryId()).orElseThrow();
        Item finishedItem = historyItemWithExecution(historyQuery, reservation, ExecutionStatus.SUCCEEDED);
        assertThat(finishedJob.finishedAt()).isNotNull();
        assertThat(finishedItem.status()).isEqualTo(finalStatus);
        assertThat(receipt.finishedAt()).isAfterOrEqualTo(retryResponseReleasedAt);
        assertThat(finishedItem.finishedAt()).isEqualTo(receipt.finishedAt());
        assertThat(finishedItem.createdAt()).isEqualTo(scheduledItem.createdAt());
        if (!stillAgreed) {
            assertThat(receipt.version()).isEqualTo(scheduled.version() + 1);
        }

        // 재동의한 뒤에도 완료된 작업의 원본·재시도 신호는 같은 종료 기록을 보존한다.
        consent.respondWith(ConsentReply.AGREED);
        replayJobSignals(reservation.jobId(), signals);
        assertThat(jobs.findById(reservation.jobId())).contains(finishedJob);
        assertThat(deliveries.findByKey(MarketingScenario.RESTOCK, Long.parseLong(member), subject)).contains(receipt);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.SUCCEEDED)).isEqualTo(finishedItem);
        assertThat(jobSignals(reservation.jobId())).containsExactlyElementsOf(signals);
        assertThat(marketingJobStatuses(member, subject)).containsExactly("SUCCEEDED");
        assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
        assertThat(consent.requests.get()).isEqualTo(3);
        int dispatches = stillAgreed ? 1 : 0;
        verify(sender, times(dispatches)).send(argThat(delivery -> belongsTo(delivery, reservation)));
        assertThat(stubAcceptances(MarketingScenario.RESTOCK)).isEqualTo(stubCountBefore + dispatches);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sameAutomaticRetryWaitsDuringQuietHoursAndUsesLatestConsentAfterward(boolean stillAgreed) throws Exception {
        String member = stillAgreed ? "9007199254741011" : "9007199254741012";
        String subject = "sku:101:s:quiet-retry";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        var campaign = activateRestockCampaign();
        long jobsBefore = marketingJobCount();
        Instant from = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        String trigger = restockEnvelope(member, subject);
        var reservation = reserveWithPausedWorker(member, subject, trigger);
        var scheduled = deliveries.findById(reservation.deliveryId()).orElseThrow();
        JsonNode scheduledHistory = assertCampaignDelivery(campaign, from, scheduled);
        assertThat(consent.requests.get()).isEqualTo(1);

        Instant quietStart = Instant.now().atOffset(ZoneOffset.UTC).plusDays(1)
            .with(marketingProperties.quietStart()).toInstant();
        Instant quietEnd = marketingProperties.quietHours().nextAllowed(quietStart);
        Clock handlerClock = mock(Clock.class);
        var time = new AtomicReference<>(CompletableFuture.completedFuture(quietStart.minusSeconds(1)));
        when(handlerClock.instant()).thenAnswer(invocation -> time.get().get(35, SECONDS));
        // 발송 판단 시계만 제어한다. 작업 백오프, 인증 및 브로커는 기존 시계를 쓴다.
        Object originalClock = ReflectionTestUtils.getField(marketingHandler, "clock");
        ReflectionTestUtils.setField(marketingHandler, "clock", handlerClock);
        try {
            var firstResponse = consent.holdResponse();
            worker().resume();
            try {
                await().atMost(TIMEOUT).untilAsserted(() -> assertThat(consent.requests.get()).isEqualTo(2));
                pauseWorker();
            } finally {
                firstResponse.complete(ConsentReply.UNAVAILABLE);
            }
            awaitJob(reservation, JobStatus.QUEUED, 1, "MARKETING_CONSENT_UNAVAILABLE");
            assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
            assertThat(campaignDeliveries(campaign, from)).containsExactly(scheduledHistory);
            assertJobSignalAttempts(reservation, jobSignals(reservation.jobId()), 0, 1);

            var quietRetry = new CompletableFuture<Instant>();
            time.set(quietRetry);
            worker().resume();
            try {
                await().atMost(TIMEOUT).untilAsserted(() ->
                    assertThat(jobs.findById(reservation.jobId())).hasValueSatisfying(job -> {
                        assertThat(job.status()).isEqualTo(JobStatus.RUNNING);
                        assertThat(job.attempt()).isEqualTo(2);
                    }));
                pauseWorker();
            } finally {
                quietRetry.complete(quietStart);
            }
            awaitJob(reservation, JobStatus.QUEUED, 2, "MARKETING_DELIVERY_QUIET_HOURS");
            assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
            assertThat(campaignDeliveries(campaign, from)).containsExactly(scheduledHistory);
            assertThat(consent.requests.get()).isEqualTo(2);
            verify(sender, times(0)).send(argThat(delivery -> belongsTo(delivery, reservation)));
            List<String> signals = jobSignals(reservation.jobId());
            assertJobSignalAttempts(reservation, signals, 0, 1, 2);

            consent.respondWith(stillAgreed ? ConsentReply.AGREED : ConsentReply.DENIED);
            time.set(CompletableFuture.completedFuture(quietEnd));
            worker().resume();
            MarketingDeliveryStatus expectedStatus = stillAgreed
                ? MarketingDeliveryStatus.STUB_ACCEPTED : MarketingDeliveryStatus.SKIPPED_NO_CONSENT;
            awaitCompletion(reservation, expectedStatus, 3);
            Job finishedJob = jobs.findById(reservation.jobId()).orElseThrow();
            MarketingDelivery receipt = deliveries.findById(reservation.deliveryId()).orElseThrow();
            assertThat(receipt.scheduledAt()).isEqualTo(scheduled.scheduledAt());
            assertThat(receipt.finishedAt()).isEqualTo(quietEnd);
            JsonNode finishedHistory = assertCampaignDelivery(campaign, from, receipt);
            assertThat(finishedHistory.get("createdAt")).isEqualTo(scheduledHistory.get("createdAt"));

            // 재동의하고 같은 시나리오의 캠페인을 교체해도 원본 신호는 첫 귀속과 종료 기록을 보존한다.
            endCampaign(campaign);
            var replacement = activateRestockCampaign();
            consent.respondWith(ConsentReply.AGREED);
            replayRestockTrigger(member, trigger);
            replayJobSignals(reservation.jobId(), signals);
            assertThat(jobs.findById(reservation.jobId())).contains(finishedJob);
            assertThat(deliveries.findById(reservation.deliveryId())).contains(receipt);
            assertThat(campaignDeliveries(campaign, from)).containsExactly(finishedHistory);
            assertThat(campaignDeliveries(replacement, from)).isEmpty();
            assertThat(consent.requests.get()).isEqualTo(3);
            assertThat(marketingJobCount()).isEqualTo(jobsBefore + 1);
            assertThat(jobSignals(reservation.jobId())).containsExactlyElementsOf(signals);
            verify(sender, times(stillAgreed ? 1 : 0)).send(argThat(delivery -> belongsTo(delivery, reservation)));
        } finally {
            ReflectionTestUtils.setField(marketingHandler, "clock", originalClock);
        }
    }

    @Test
    void consentLookupExhaustionLeavesTheReservationScheduledWhenAgreementReturns() throws Exception {
        String member = "9007199254741003";
        String subject = "sku:101:s:consent-exhaustion";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        long jobCountBefore = marketingJobCount();
        Instant from = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        Reservation reservation = reserveWithPausedWorker(member, subject);
        var historyQuery = new MarketingDeliveryHistoryQuery(from, from.plus(Duration.ofMinutes(10)), MarketingDeliveryStatus.SCHEDULED, null, 100);
        MarketingDelivery scheduled = deliveries.findById(reservation.deliveryId()).orElseThrow();
        Item initial = historyItemWithExecution(historyQuery, reservation, ExecutionStatus.QUEUED);
        assertThat(initial.finishedAt()).isNull();
        assertThat(consent.requests.get()).isEqualTo(1);

        for (int attempt = 1; attempt <= 2; attempt++) {
            int requests = attempt + 1;
            CompletableFuture<ConsentReply> held = consent.holdResponse();
            worker().resume();
            try {
                await().atMost(TIMEOUT).untilAsserted(() -> assertThat(consent.requests.get()).isEqualTo(requests));
                pauseWorker();
            } finally {
                held.complete(ConsentReply.UNAVAILABLE);
            }

            Job waiting = awaitJob(reservation, JobStatus.QUEUED, attempt, "MARKETING_CONSENT_UNAVAILABLE");
            assertThat(waiting.finishedAt()).isNull();
            assertAdminOutcome(waiting, "일시적인 오류로 잠시 뒤 다시 시도합니다.");
            assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
            assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.RETRY_WAITING)).isEqualTo(initial);
        }

        consent.respondWith(ConsentReply.UNAVAILABLE);
        worker().resume();
        Job failed = awaitJob(reservation, JobStatus.FAILED, 3, "MARKETING_CONSENT_UNAVAILABLE");
        assertThat(failed.finishedAt()).isNotNull();
        assertAdminOutcome(failed, "수신 동의를 확인하지 못해 보내지 않았습니다.");
        assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.FAILED)).isEqualTo(initial);
        List<String> signals = jobSignals(reservation.jobId());
        assertJobSignalAttempts(reservation, signals, 0, 1, 2);
        assertThat(consent.requests.get()).isEqualTo(4);

        consent.respondWith(ConsentReply.AGREED);
        // 새 봉투의 같은 업무 키가 정상 소비되어도 소진된 작업 대신 새 작업을 만들지 않는다.
        replayRestockTrigger(member, restockEnvelope(member, subject));
        replayJobSignals(reservation.jobId(), signals);
        assertThat(jobs.findById(reservation.jobId())).contains(failed);
        assertThat(deliveries.findByKey(MarketingScenario.RESTOCK, Long.parseLong(member), subject)).contains(scheduled);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.FAILED)).isEqualTo(initial);
        assertThat(jobSignals(reservation.jobId())).containsExactlyElementsOf(signals);
        assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 1);
        assertThat(consent.requests.get()).isEqualTo(4);

        // 동의 조회 복구 뒤에도 새 업무 키의 완료가 소진된 예약의 상태를 바꾸지 않는다.
        Reservation next = reserveWithPausedWorker(member, "sku:101:s:after-consent-exhaustion");
        assertThat(next.deliveryId()).isNotEqualTo(reservation.deliveryId());
        assertThat(next.jobId()).isNotEqualTo(reservation.jobId());
        var queuedPage = history.readWithExecution(historyQuery);
        assertThat(queuedPage.executionByDeliveryId())
            .containsEntry(reservation.deliveryId(), ExecutionStatus.FAILED)
            .containsEntry(next.deliveryId(), ExecutionStatus.QUEUED);
        worker().resume();
        awaitCompletion(next, MarketingDeliveryStatus.STUB_ACCEPTED, 1);

        var allStatuses = new MarketingDeliveryHistoryQuery(historyQuery.createdFromInclusive(), historyQuery.createdToExclusive(), null, null, 100);
        var finishedPage = history.readWithExecution(allStatuses);
        assertThat(finishedPage.page().items())
            .filteredOn(item -> item.deliveryId() == reservation.deliveryId() || item.deliveryId() == next.deliveryId())
            .extracting(Item::deliveryId, Item::status)
            .containsExactlyInAnyOrder(tuple(reservation.deliveryId(), MarketingDeliveryStatus.SCHEDULED),
                tuple(next.deliveryId(), MarketingDeliveryStatus.STUB_ACCEPTED));
        assertThat(finishedPage.executionByDeliveryId())
            .containsEntry(reservation.deliveryId(), ExecutionStatus.FAILED)
            .containsEntry(next.deliveryId(), ExecutionStatus.SUCCEEDED);
        var scheduledPage = history.readWithExecution(historyQuery);
        assertThat(scheduledPage.page().items()).extracting(Item::deliveryId)
            .contains(reservation.deliveryId()).doesNotContain(next.deliveryId());
        assertThat(scheduledPage.executionByDeliveryId())
            .containsEntry(reservation.deliveryId(), ExecutionStatus.FAILED)
            .doesNotContainKey(next.deliveryId());
        assertThat(jobs.findById(reservation.jobId())).contains(failed);
        assertThat(deliveries.findById(reservation.deliveryId())).contains(scheduled);
        assertAdminOutcome(jobs.findById(next.jobId()).orElseThrow(), null);
        assertThat(marketingJobCount()).isEqualTo(jobCountBefore + 2);
        assertThat(consent.requests.get()).isEqualTo(6);
        verify(sender, times(0)).send(argThat(delivery -> belongsTo(delivery, reservation)));
        verify(sender).send(argThat(delivery -> belongsTo(delivery, next)));
    }

    @ParameterizedTest
    @CsvSource({
        "TEST_ACCEPTED, TEST_ACCEPTED, SUCCEEDED,",
        "REJECTED, CHANNEL_REJECTED, FAILED, MARKETING_CHANNEL_REJECTED",
        "UNKNOWN, OUTCOME_UNKNOWN, FAILED, " + UNKNOWN_ERROR,
        ", OUTCOME_UNKNOWN, FAILED, " + UNKNOWN_ERROR
    })
    void channelResultFinishesInOneAttemptAndJobReplayDoesNotDispatchAgain(
        MarketingChannelResult channelResult, MarketingDeliveryStatus deliveryStatus, JobStatus jobStatus, String errorCode
    ) throws Exception {
        String member = "9007199254740998";
        String subject = "sku:101:s:outcome-" + (channelResult == null ? "no-reply" : channelResult.name());
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        Reservation reservation = reserveWithPausedWorker(member, subject);
        doReturn(channelResult).when(sender).send(argThat(delivery -> belongsTo(delivery, reservation)));
        worker().resume();

        Job finishedJob = awaitJob(reservation, jobStatus, 1, errorCode);
        MarketingDelivery receipt = deliveries.findById(reservation.deliveryId()).orElseThrow();
        assertThat(receipt.status()).isEqualTo(deliveryStatus);
        assertThat(receipt.finishedAt()).isNotNull();
        String notice = switch (deliveryStatus) {
            case CHANNEL_REJECTED -> "마케팅 채널이 메시지 요청을 거절했습니다.";
            case OUTCOME_UNKNOWN -> UNKNOWN_NOTICE;
            default -> null;
        };
        assertAdminOutcome(finishedJob, notice);
        List<String> signals = jobSignals(reservation.jobId());
        assertJobSignalAttempts(reservation, signals, 0);

        assertReplayPreservesOutcome(reservation, finishedJob, receipt, signals, consent);
    }

    @Test
    void lostProviderReplyPreservesUnknownHistoryWithoutRetry() throws Exception {
        String member = "9007199254741000";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        var campaign = activateRestockCampaign();
        Instant from = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        Instant to = from.plus(Duration.ofMinutes(10));
        Reservation reservation = reserveWithPausedWorker(member, "sku:101:s:provider-reply-timeout");
        var attempted = new AtomicReference<MarketingDelivery>();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            attempted.set(deliveries.findById(reservation.deliveryId()).orElseThrow());
            throw new UncheckedIOException(new SocketTimeoutException("Synthetic reply timed out after receiving the request"));
        }).when(sender).send(argThat(delivery -> belongsTo(delivery, reservation)));
        worker().resume();

        Job finishedJob = awaitJob(reservation, JobStatus.FAILED, 1, UNKNOWN_ERROR);
        assertAdminOutcome(finishedJob, UNKNOWN_NOTICE);
        MarketingDelivery receipt = deliveries.findById(reservation.deliveryId()).orElseThrow();
        assertThat(receipt.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        assertThat(receipt.finishedAt()).isNotNull();
        assertThat(attempted).hasValue(receipt);
        JsonNode campaignOutcome = assertCampaignDelivery(campaign, from, receipt);

        var unknownQuery = new MarketingDeliveryHistoryQuery(from, to, MarketingDeliveryStatus.OUTCOME_UNKNOWN, null, 100);
        Item observed = historyItemWithExecution(unknownQuery, reservation, ExecutionStatus.FAILED);
        assertThat(observed.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
        assertThat(observed.finishedAt()).isEqualTo(receipt.finishedAt());
        for (var status : List.of(MarketingDeliveryStatus.STUB_ACCEPTED, MarketingDeliveryStatus.TEST_ACCEPTED, MarketingDeliveryStatus.CHANNEL_REJECTED)) {
            var query = new MarketingDeliveryHistoryQuery(from, to, status, null, 100);
            assertThat(history.read(query).items()).extracting(Item::deliveryId).doesNotContain(reservation.deliveryId());
        }

        List<String> signals = jobSignals(reservation.jobId());
        assertJobSignalAttempts(reservation, signals, 0);
        assertReplayPreservesOutcome(reservation, finishedJob, receipt, signals, consent);
        assertThat(historyItemWithExecution(unknownQuery, reservation, ExecutionStatus.FAILED)).isEqualTo(observed);
        assertThat(campaignDeliveries(campaign, from)).containsExactly(campaignOutcome);
    }

    @Test
    void consentWithdrawalDuringResultWriteRetryPreservesTheUnknownOutcome() throws Exception {
        String member = "9007199254740999";
        ConsentStub consent = consentFor(member, ConsentReply.AGREED);
        Instant from = Instant.now().truncatedTo(ChronoUnit.MICROS).minusSeconds(1);
        Reservation reservation = reserveWithPausedWorker(member, "sku:101:s:outcome-save-failure");
        var historyQuery = new MarketingDeliveryHistoryQuery(from, from.plus(Duration.ofMinutes(10)), null, null, 100);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.QUEUED).status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
        var attempted = new CompletableFuture<MarketingDelivery>();
        var reply = new CompletableFuture<MarketingChannelResult>();
        doAnswer(invocation -> {
            attempted.complete(deliveries.findById(reservation.deliveryId()).orElseThrow());
            return reply.get(TIMEOUT.toSeconds(), SECONDS);
        }).when(sender).send(argThat(delivery -> belongsTo(delivery, reservation)));

        // 이 테스트 DB에서 합성 수락 결과 기록만 거절해, 호출 전 기록은 커밋된 상태로 남긴다.
        jdbc.execute("""
            alter table operations.marketing_delivery add constraint ck_test_marketing_outcome_write
            check (id <> %d or status <> 'TEST_ACCEPTED') not valid
            """.formatted(reservation.deliveryId()));
        MarketingDelivery receipt;
        Item observed;
        List<String> signals;
        try {
            worker().resume();
            receipt = attempted.get(TIMEOUT.toSeconds(), SECONDS);
            assertThat(receipt.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
            assertThat(receipt.finishedAt()).isNotNull();
            observed = historyItemWithExecution(historyQuery, reservation, ExecutionStatus.RUNNING);
            assertThat(observed.status()).isEqualTo(MarketingDeliveryStatus.OUTCOME_UNKNOWN);
            assertThat(observed.finishedAt()).isEqualTo(receipt.finishedAt());
            pauseWorker();
            reply.complete(MarketingChannelResult.TEST_ACCEPTED);

            Job queued = awaitJob(reservation, JobStatus.QUEUED, 1, Job.HANDLER_ERROR);
            assertThat(queued.finishedAt()).isNull();
            assertAdminOutcome(queued, "일시적인 오류로 잠시 뒤 다시 시도합니다.");
            assertThat(deliveries.findById(reservation.deliveryId())).contains(receipt);
            assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.RETRY_WAITING)).isEqualTo(observed);
            signals = jobSignals(reservation.jobId());
            assertJobSignalAttempts(reservation, signals, 0, 1);
        } finally {
            reply.complete(MarketingChannelResult.TEST_ACCEPTED);
            jdbc.execute("alter table operations.marketing_delivery drop constraint ck_test_marketing_outcome_write");
        }

        // 채널 호출 전에 커밋한 미확정 기록은 이후 철회로 바뀌지 않는다.
        consent.respondWith(ConsentReply.DENIED);
        worker().resume();
        Job finishedJob = awaitJob(reservation, JobStatus.FAILED, 2, UNKNOWN_ERROR);
        assertAdminOutcome(finishedJob, UNKNOWN_NOTICE);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.FAILED)).isEqualTo(observed);
        assertReplayPreservesOutcome(reservation, finishedJob, receipt, signals, consent);
        assertThat(historyItemWithExecution(historyQuery, reservation, ExecutionStatus.FAILED)).isEqualTo(observed);
    }

    private Detail activateRestockCampaign() {
        var command = new MarketingCampaignCommands.Create("합성 캠페인", MarketingScenario.RESTOCK, "제목", "본문");
        Detail draft = campaigns.create(TestTokens.MEMBER_ID, command);
        activeCampaign = campaigns.activate(TestTokens.MEMBER_ID, campaignChange(draft));
        return activeCampaign;
    }

    private void endCampaign(Detail campaign) {
        campaigns.end(TestTokens.MEMBER_ID, campaignChange(campaign));
        activeCampaign = null;
    }

    private static MarketingCampaignCommands.ChangeStatus campaignChange(Detail campaign) {
        return new MarketingCampaignCommands.ChangeStatus(Long.parseLong(campaign.campaignId()), campaign.version());
    }

    private JsonNode campaignDeliveries(Detail campaign, Instant from) {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.STAFF).tokenValue();
        var result = mvc.get().uri("/api/v1/admin/campaigns/{id}/deliveries?createdFrom={from}&createdTo={to}",
                campaign.campaignId(), from, from.plus(Duration.ofMinutes(10)))
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange();
        assertThat(result).hasStatusOk();
        JsonNode page = JSON.readTree(result.getResponse().getContentAsByteArray()).at("/dataBody");
        assertThat(page.get("hasNext").booleanValue()).isFalse();
        assertThat(page.get("nextCursor").isNull()).isTrue();
        return page.get("deliveries");
    }

    private JsonNode assertCampaignDelivery(Detail campaign, Instant from, MarketingDelivery delivery) {
        JsonNode rows = campaignDeliveries(campaign, from);
        assertThat(rows).hasSize(1);
        JsonNode item = rows.get(0);
        assertThat(item.get("deliveryId").stringValue()).isEqualTo(Long.toString(delivery.id()));
        assertThat(item.at("/status/code").stringValue()).isEqualTo(delivery.status().name());
        assertThat(item.get("scheduledAt").stringValue()).isEqualTo(delivery.scheduledAt().toString());
        assertThat(item.get("finishedAt").stringValue()).isEqualTo(delivery.finishedAt() == null ? null : delivery.finishedAt().toString());
        return item;
    }

    private Item historyItemWithExecution(MarketingDeliveryHistoryQuery query, Reservation reservation, ExecutionStatus expected) {
        var observed = history.readWithExecution(query);
        assertThat(observed.executionByDeliveryId()).containsEntry(reservation.deliveryId(), expected);
        return observed.page().items().stream().filter(item -> item.deliveryId() == reservation.deliveryId()).findFirst().orElseThrow();
    }

    private Job awaitJob(Reservation reservation, JobStatus status, int attempt, String errorCode) {
        await().atMost(TIMEOUT).untilAsserted(() -> assertThat(jobs.findById(reservation.jobId())).hasValueSatisfying(job -> {
            assertThat(job.status()).isEqualTo(status);
            assertThat(job.attempt()).isEqualTo(attempt);
            assertThat(job.errorCode()).isEqualTo(errorCode);
            assertThat(job.dedupKey()).isEqualTo("marketing-delivery:" + reservation.deliveryId());
        }));
        return jobs.findById(reservation.jobId()).orElseThrow();
    }

    private void assertAdminOutcome(Job job, String notice) {
        JobAdminResponse response = jobAdmin.getJob(job.id(), 230L, Set.of(AdminPermission.REPORT_READ, AdminPermission.CS_READ));
        assertThat(response.jobId()).isEqualTo(Long.toString(job.id()));
        assertThat(response.status().code()).isEqualTo(job.status().name());
        assertThat(response.notice()).isEqualTo(notice);
        assertThat(response.cancellable()).isEqualTo(job.status().isActive());
        assertThat(response.finishedAt()).isEqualTo(job.finishedAt());
    }

    private void assertJobSignalAttempts(Reservation reservation, List<String> signals, Integer... attempts) {
        List<JobRunMessage> messages = signals.stream().map(signal -> codec.payload(codec.decode(signal), JobRunMessage.class)).toList();
        assertThat(messages).allSatisfy(message -> assertThat(message.jobId()).isEqualTo(Long.toString(reservation.jobId())));
        assertThat(messages).map(JobRunMessage::attempt).containsExactly(attempts);
    }

    private void assertReplayPreservesOutcome(
        Reservation reservation, Job job, MarketingDelivery receipt, List<String> signals, ConsentStub consent
    ) throws Exception {
        assertThat(job.finishedAt()).isNotNull();
        replayJobSignals(reservation.jobId(), signals);
        assertThat(jobs.findById(reservation.jobId())).contains(job);
        assertThat(deliveries.findById(reservation.deliveryId())).contains(receipt);
        assertThat(jobSignals(reservation.jobId())).containsExactlyElementsOf(signals);
        assertThat(consent.requests.get()).isEqualTo(2);
        verify(sender).send(argThat(delivery -> belongsTo(delivery, reservation)));
    }

    private static boolean belongsTo(MarketingDelivery delivery, Reservation reservation) {
        return delivery != null && delivery.id() == reservation.deliveryId();
    }

    private Reservation reserveWithPausedWorker(String member, String subject) throws Exception {
        return reserveWithPausedWorker(member, subject, restockEnvelope(member, subject));
    }

    private Reservation reserveWithPausedWorker(String member, String subject, String trigger) throws Exception {
        ContainerTestUtils.waitForAssignment(listeners.getListenerContainer("marketing-trigger"), 2);
        ContainerTestUtils.waitForAssignment(worker(), 1);
        pauseWorker();
        send(PRODUCT_TOPIC, member, trigger);
        return awaitReservation(MarketingScenario.RESTOCK, member, subject);
    }

    private Reservation awaitReservation(MarketingScenario scenario, String member, String subject) {
        long memberId = Long.parseLong(member);
        var delivery = await().atMost(TIMEOUT).until(
            () -> deliveries.findByKey(scenario, memberId, subject), Optional::isPresent).orElseThrow();
        var job = jobs.findActiveByDedupKey("MARKETING_DELIVERY", "marketing-delivery:" + delivery.id()).orElseThrow();
        assertThat(delivery.status()).isEqualTo(MarketingDeliveryStatus.SCHEDULED);
        assertThat(delivery.finishedAt()).isNull();
        assertThat(job.status()).isEqualTo(JobStatus.QUEUED);
        assertThat(job.attempt()).isZero();
        return new Reservation(delivery.id(), job.id());
    }

    private void awaitCompletion(Reservation reservation, MarketingDeliveryStatus status, int attempts) {
        await().atMost(TIMEOUT).untilAsserted(() -> {
            assertThat(jobs.findById(reservation.jobId())).hasValueSatisfying(job -> {
                assertThat(job.status()).isEqualTo(JobStatus.SUCCEEDED);
                assertThat(job.attempt()).isEqualTo(attempts);
                assertThat(job.errorCode()).isNull();
            });
            assertThat(deliveries.findById(reservation.deliveryId())).hasValueSatisfying(delivery -> {
                assertThat(delivery.status()).isEqualTo(status);
                assertThat(delivery.finishedAt()).isNotNull();
            });
        });
    }

    private MessageListenerContainer worker() {
        return listeners.getListenerContainer("job-runner");
    }

    private void pauseWorker() {
        worker().pause();
        await().atMost(TIMEOUT).until(worker()::isContainerPaused);
    }

    private double stubAcceptances(MarketingScenario scenario) {
        return metrics.counter("marketing.delivery.stub.accepted", "scenario", scenario.name()).count();
    }

    private List<String> jobSignals(long jobId) {
        return jdbc.queryForList("""
            select payload from operations.outbox where event_type = 'job-run' and aggregate_id = ? order by id
            """, String.class, Long.toString(jobId));
    }

    private void replayRestockTrigger(String member, String trigger) throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            var dltOffsets = Map.of(PRODUCT_DLT, OffsetSpec.latest());
            long beforeReplay = admin.listOffsets(dltOffsets).all().get(5, SECONDS).get(PRODUCT_DLT).offset();
            long replayOffset = send(PRODUCT_TOPIC, member, trigger);
            awaitCommitted(admin, TRIGGER_GROUP, PRODUCT_PARTITION, replayOffset);
            assertThat(admin.listOffsets(dltOffsets).all().get(5, SECONDS).get(PRODUCT_DLT).offset()).isEqualTo(beforeReplay);
        }
    }

    private void replayJobSignals(long jobId, List<String> signals) throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker.getBrokersAsString()))) {
            for (String signal : signals) {
                long offset = kafka.send(JOB_TOPIC, Long.toString(jobId), signal).get(10, SECONDS).getRecordMetadata().offset();
                awaitCommitted(admin, worker().getGroupId(), new TopicPartition(JOB_TOPIC, 0), offset);
            }
            var jobDlt = new TopicPartition(JOB_TOPIC + ".dlt", 0);
            assertThat(admin.listOffsets(Map.of(jobDlt, OffsetSpec.latest())).all().get(5, SECONDS).get(jobDlt).offset()).isZero();
        }
    }

    private void awaitCommitted(Admin admin, String group, TopicPartition partition, long offset) {
        await().atMost(TIMEOUT).untilAsserted(() -> {
            var offsets = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata().get(5, SECONDS);
            assertThat(offsets).containsKey(partition);
            assertThat(offsets.get(partition).offset()).isGreaterThanOrEqualTo(offset + 1);
        });
    }

    private String restockEnvelope(String memberId, String subjectKey) {
        // Product RestockTriggerFlowIntegrationTest가 확인하는 v1 outbox 계약이다.
        Instant occurredAt = Instant.now();
        return codec.encode(new EventEnvelope(UUID.randomUUID(), "marketing-trigger", 1, occurredAt, "product", "restock-alert", memberId,
            codec.toTree(Map.of("scenario", "RESTOCK", "memberId", memberId, "subjectKey", subjectKey, "occurredAt", occurredAt))));
    }

    private String abandonedCartEnvelope(String memberId, String subjectKey) {
        // #839의 CartAbandonmentTriggerAdapter와 CartAbandonmentPostgresTest가 고정한 order outbox v1 계약이다.
        Instant occurredAt = Instant.now();
        return codec.encode(new EventEnvelope(UUID.randomUUID(), "marketing-trigger", 1, occurredAt, "order", "cart-abandonment", memberId,
            codec.toTree(Map.of("scenario", "ABANDONED_CART", "memberId", memberId, "subjectKey", subjectKey, "occurredAt", occurredAt))));
    }

    private long send(String topic, String memberId, String message) throws Exception {
        return kafka.send(topic, memberId, message).get(10, SECONDS).getRecordMetadata().offset();
    }

    private long marketingJobCount() {
        return jdbc.queryForObject("select count(*) from operations.job where type = 'MARKETING_DELIVERY'", Long.class);
    }

    private List<String> marketingJobStatuses(String member, String subject) {
        return jdbc.queryForList("""
            select j.status from operations.job j
            join operations.marketing_delivery d on j.dedup_key = 'marketing-delivery:' || d.id
            where j.type = 'MARKETING_DELIVERY' and d.member_id = ? and d.subject_key = ?
            """, String.class, Long.valueOf(member), subject);
    }

    private static ConsentStub consentFor(String member, ConsentReply reply) {
        ConsentStub consent = new ConsentStub();
        consent.respondWith(reply);
        CONSENTS.put(member, consent);
        return consent;
    }

    private record Reservation(long deliveryId, long jobId) {}

    private enum ConsentReply {
        AGREED, DENIED, UNAVAILABLE
    }

    private static final class ConsentStub {
        private final AtomicReference<CompletableFuture<ConsentReply>> response = new AtomicReference<>();
        private final AtomicInteger requests = new AtomicInteger();

        private void respondWith(ConsentReply reply) {
            response.set(CompletableFuture.completedFuture(reply));
        }

        private CompletableFuture<ConsentReply> holdResponse() {
            var pending = new CompletableFuture<ConsentReply>();
            response.set(pending);
            return pending;
        }

        private ConsentReply reply() {
            var next = response.get();
            requests.incrementAndGet();
            try {
                return next.get(35, SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            } catch (ExecutionException | TimeoutException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }

    private static HttpServer startAuth() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/marketing-consents/query", exchange -> {
                try (exchange) {
                    if (!isOperationsServiceToken(AUTH_TOKENS, exchange.getRequestHeaders().getFirst("Authorization"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    var members = JSON.readTree(exchange.getRequestBody()).path("memberIds");
                    var memberId = members.path(0);
                    String member = memberId.isIntegralNumber() ? memberId.asString() : "";
                    ConsentStub consent = CONSENTS.get(member);
                    if (!exchange.getRequestMethod().equals("POST") || !exchange.getRequestURI().getPath().equals("/internal/v1/marketing-consents/query")
                        || !members.isArray() || members.size() != 1 || consent == null) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    ConsentReply reply = consent.reply();
                    if (reply == ConsentReply.UNAVAILABLE) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    String response = """
                        {"dataHeader":{"success":true},"dataBody":{"members":[{"memberId":"%s","marketingAgreed":%s}]}}
                        """.formatted(member, reply == ConsentReply.AGREED);
                    byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
            });
            server.createContext("/internal/v1/carts/abandonment-eligibility", exchange -> {
                try (exchange) {
                    if (!isOperationsServiceToken(ORDER_TOKENS, exchange.getRequestHeaders().getFirst("Authorization"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    var request = JSON.readTree(exchange.getRequestBody());
                    String member = request.path("memberId").isString() ? request.path("memberId").asString() : "";
                    String generation = request.path("expectedGeneration").isString() ? request.path("expectedGeneration").asString() : "";
                    CART_REQUESTS.add(member + "/" + generation);
                    Boolean eligible = CART_GENERATIONS.get(generation);
                    if (!exchange.getRequestMethod().equals("POST") || request.size() != 2 || member.isEmpty() || eligible == null) {
                        exchange.sendResponseHeaders(400, -1);
                        return;
                    }
                    byte[] bytes = """
                        {"dataHeader":{"success":true},"dataBody":{"eligible":%s}}
                        """.formatted(eligible).getBytes(StandardCharsets.UTF_8);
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

    private static boolean isOperationsServiceToken(JwtDecoder target, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        try {
            return "operations-service".equals(target.decode(authorization.substring("Bearer ".length())).getClaimAsString("iss"));
        } catch (JwtException exception) {
            return false;
        }
    }
}
