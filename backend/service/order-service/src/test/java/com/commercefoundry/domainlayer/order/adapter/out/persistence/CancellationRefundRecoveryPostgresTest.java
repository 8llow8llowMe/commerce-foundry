package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.order.adapter.out.client.PaymentCancelClientAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.client.StockRestorationClientAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.PaymentCancelClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.feign.StockRestorationClient;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentCancelVoidInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.PaymentExternalRefundInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.client.support.StockReservationInternalResponseSupport;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom.ClaimCustomRepositoryImpl;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ClaimAdminDetailInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.application.model.CancellationStepOutcome;
import com.commercefoundry.domainlayer.order.application.port.out.*;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimAdminRecoveryProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimCancellationRejectionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimRefundConfirmationPaymentProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ClaimReturnDecisionProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationPipelineProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderCancellationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.*;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.support.OrderReturnTestConfig;
import com.commercefoundry.global.properties.ClaimUnreconciledRefundProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.sun.net.httpserver.HttpServer;
import feign.Feign;
import feign.Request;
import feign.Retryer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import jakarta.persistence.EntityManager;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.*;
import org.springframework.transaction.support.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** PostgreSQL 독립 TX와 실제 Feign/adapter/loopback HTTP 경계다. fake 원장은 실제 PG 환불 증거가 아니다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"})
@Import({OrderReturnTestConfig.class, CancellationRefundRecoveryPostgresTest.HttpClients.class, QuerydslConfigurer.class, ClaimCustomRepositoryImpl.class,
    ClaimAdminQueryAdapter.class, ClaimAdminProcessor.class, ClaimCancellationRejectionProcessor.class, ClaimReturnDecisionProcessor.class})
class CancellationRefundRecoveryPostgresTest {
    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final AtomicLong IDS = new AtomicLong(97_000_000);
    private static final Instant NOW = Instant.parse("2000-01-01T00:00:00Z");
    private static final ExecutorService THREADS = Executors.newVirtualThreadPerTaskExecutor();
    private static final List<String> REQUESTS = new CopyOnWriteArrayList<>();
    private static final Map<String, String> SUCCEEDED = new ConcurrentHashMap<>();
    /** fake payment 의 외부 확인 환불 원장 — claimId → 첫 요청 지문 (#693). */
    private static final Map<String, String> EXTERNAL_RECORDED = new ConcurrentHashMap<>();
    /** fake payment 의 대조 불가 결제 여부와 근거 기록 — claimId → 환불일|이체 확인번호 (#879). 근거 있는 요청만 기록한다. */
    private static final AtomicBoolean UNRECONCILABLE = new AtomicBoolean();
    private static final Map<String, String> EVIDENCE_RECORDED = new ConcurrentHashMap<>();
    /** 기록한 뒤 응답을 붙잡는다 — order 는 read timeout 으로 결과를 받지 못한다 (#879). */
    private static volatile CountDownLatch releaseExternalResponse = new CountDownLatch(0);
    private static final Map<String, String> RESTORED = new ConcurrentHashMap<>();
    private static final AtomicBoolean DROP_RESTORATION_RESPONSE = new AtomicBoolean();
    private static final AtomicInteger RESTORES = new AtomicInteger();
    private static final AtomicBoolean DROP = new AtomicBoolean();
    private static volatile CountDownLatch entered = new CountDownLatch(0), release = new CountDownLatch(0);
    private static volatile CountDownLatch releaseRefundReplay = new CountDownLatch(0);
    private static HttpServer server;
    @Autowired OrderRepositoryPort orders;
    @Autowired ClaimRepositoryPort claims;
    @Autowired OrderCancellationPipelineProcessor pipeline;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;
    @Autowired OrderPaymentRepositoryPort payments;
    @Autowired ClaimAdminRecoveryProcessor recovery;
    @Autowired ClaimAdminProcessor claimAdmin;
    @Autowired Clock clock;
    /** @Primary 루프백 HTTP 어댑터(HttpClients#httpPayment) — 설정의 목이 아니다. */
    @Autowired PaymentCancelPort paymentCancelPort;
    @MockitoSpyBean ClaimRepositoryAdapter adapter;
    @MockitoSpyBean OrderCancellationProcessor processor;
    private final AtomicInteger conflicts = new AtomicInteger();
    private final AtomicBoolean failCommit = new AtomicBoolean();
    private final AtomicBoolean failFlush = new AtomicBoolean();
    private final AtomicBoolean failAfterCommit = new AtomicBoolean();
    private Runnable beforeFallback = () -> { };

    @BeforeEach
    void resetFaults() {
        ClaimRepositoryAdapter adapterSpy = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(adapter);
        OrderCancellationProcessor processorSpy = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(processor);
        REQUESTS.clear(); SUCCEEDED.clear(); EXTERNAL_RECORDED.clear(); RESTORES.set(0); DROP.set(false);
        RESTORED.clear(); DROP_RESTORATION_RESPONSE.set(false);
        UNRECONCILABLE.set(false); EVIDENCE_RECORDED.clear(); releaseExternalResponse = new CountDownLatch(0);
        releaseRefundReplay = new CountDownLatch(0);
        entered = new CountDownLatch(0); release = new CountDownLatch(0);
        doAnswer(call -> {
            Claim candidate = call.getArgument(0);
            if (candidate.status() == Claim.Status.REFUNDED && conflicts.getAndUpdate(value -> Math.max(0, value - 1)) > 0) {
                // 실제 별도 트랜잭션이 먼저 커밋해 두 번의 낙관적 UPDATE를 패배시킨다.
                THREADS.submit(() -> tx().executeWithoutResult(status -> {
                    Claim current = read(candidate);
                    claims.update(current.holdUntil(Instant.now().plusSeconds(60)));
                })).get(10, TimeUnit.SECONDS);
            }
            Object result = call.callRealMethod();
            if (candidate.status() == Claim.Status.REFUNDED && failFlush.getAndSet(false)) {
                jdbc.update("update orders.claim set attempt_count=-1 where id=?", candidate.id());
            }
            if (candidate.status() == Claim.Status.REFUNDED && failCommit.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void beforeCommit(boolean readOnly) { throw new IllegalStateException("injected commit failure"); }
                });
            }
            if (candidate.status() == Claim.Status.REFUNDED && failAfterCommit.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() { throw new IllegalStateException("injected post-commit observation failure"); }
                });
            }
            return result;
        }).when(adapterSpy).update(any());
        doAnswer(call -> { beforeFallback.run(); return call.callRealMethod(); }).when(processorSpy).recordConfirmedRefundWithLock(any());
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }
    private Claim read(Claim source) { return claims.findByOrderIdAndRequestKey(source.orderId(), source.requestKey()).orElseThrow(); }
    private Claim seed() {
        return seed(NOW);
    }

    private Claim seed(Instant requestedAt) {
        long id = IDS.incrementAndGet();
        Order order = Order.place(id, 7, domesticQuote(quoteLine(101, 1_000, 2)), IDS::incrementAndGet, address("KR"), IDS.incrementAndGet(), NOW);
        return tx().execute(status -> {
            orders.insert(order, OrderStatusHistory.created(IDS.incrementAndGet(), order));
            jdbc.update("update orders.orders set status='CANCEL_REQUESTED', version=version+1 where id=?", id);
            entityManager.clear();
            Order saved = orders.findById(id).orElseThrow();
            return claims.insert(Claim.requestCancellation(IDS.incrementAndGet(), saved, 77, saved.quote().totalAmount(), OrderCancelReason.OTHER,
                IDS::incrementAndGet, requestedAt, Duration.ofMinutes(2)));
        });
    }

    @Test
    void exhaustedCasFallsBackToFreshLockedTransactionAndPreservesLateSuccess() {
        Claim source = seed(); conflicts.set(2);
        Claim result = pipeline.progress(source);
        assertThat(result.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(read(source).status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(RESTORES).hasValue(1);
        assertThat(REQUESTS).hasSize(2);
    }

    @Test
    void orderChangeBeforeConfirmedRefundIsAppliedKeepsRefundAndBlocksFurtherRecovery() throws Exception {
        // 저장된 리스는 만료됐고 결제 취소 키는 유효한 상태에서 재시도 가능 여부를 비교한다.
        Instant requestedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofMinutes(10));
        Claim source = seed(requestedAt);
        Order before = orders.findById(source.orderId()).orElseThrow();
        var originalHistory = jdbc.queryForList("select * from orders.order_status_history where order_id = ? order by id", before.id());
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);

        Future<Claim> work = THREADS.submit(() -> pipeline.progress(source));
        Claim result;
        ClaimAdminDetailInfo beforeDetail;
        try {
            await(entered);
            assertThat(SUCCEEDED).containsOnlyKeys(Long.toString(source.id()));
            assertThat(read(source)).isEqualTo(source);
            beforeDetail = claimAdmin.getDetail(source.id());
            assertThat(beforeDetail.status()).isEqualTo(Claim.Status.REQUESTED);
            assertThat(beforeDetail.recovery().version()).isEqualTo(source.version());
            assertThat(beforeDetail.recovery().situation()).isEqualTo(ClaimRecoverySituation.AUTO_PROCESSING);
            assertThat(beforeDetail.recovery().retryable()).isTrue();
            assertThat(beforeDetail.recovery().nextAutomaticAttemptAt()).isEqualTo(source.nextAttemptAt());
            // 독립 커밋으로 이전 데이터의 불일치를 재현한다. 정상 주문 상태 전이로는 허용되지 않는다.
            tx().executeWithoutResult(status ->
                assertThat(jdbc.update("update orders.orders set status = 'PREPARING', version = version + 1 where id = ?", before.id())).isEqualTo(1));
        } finally {
            release.countDown();
            result = work.get(15, TimeUnit.SECONDS);
        }

        Claim recorded = read(source);
        assertThat(recorded).isEqualTo(result);
        assertThat(recorded.version()).isGreaterThan(source.version());
        assertThat(recorded.status()).isEqualTo(Claim.Status.RESTORATION_FAILED);
        assertThat(recorded.failureCode()).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
        assertThat(recorded.hasRecordedRefund()).isTrue();
        assertThat(recorded.paymentId()).isEqualTo(source.paymentId());
        assertThat(recorded.expectedRefund()).isEqualTo(source.expectedRefund());
        assertThat(recorded.nextAttemptAt()).isNull();
        assertThat(claims.existsFulfillmentHoldingCancellation(before.id())).isTrue();

        ClaimAdminDetailInfo afterDetail = claimAdmin.getDetail(source.id());
        assertThat(afterDetail.claimId()).isEqualTo(beforeDetail.claimId());
        assertThat(afterDetail.status()).isEqualTo(Claim.Status.RESTORATION_FAILED);
        assertThat(afterDetail.expectedRefund()).isEqualTo(beforeDetail.expectedRefund());
        assertThat(afterDetail.recovery().version()).isEqualTo(recorded.version());
        assertThat(afterDetail.recovery().situation()).isEqualTo(ClaimRecoverySituation.ORDER_STATUS_MISMATCH);
        assertThat(afterDetail.recovery().retryable()).isFalse();
        assertThat(afterDetail.recovery().refundConfirmable()).isFalse();
        assertThat(afterDetail.recovery().completable()).isFalse();
        assertThat(afterDetail.recovery().cancellationRejectable()).isFalse();
        assertThat(afterDetail.recovery().nextAutomaticAttemptAt()).isNull();
        assertThat(afterDetail.decisionHistory()).isEmpty();

        assertThat(pipeline.progress(recorded)).isEqualTo(recorded);
        assertThatThrownBy(() -> recovery.prepareRetry(recorded.id(), beforeDetail.recovery().version()))
            .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED));
        assertThatThrownBy(() -> recovery.prepareRetry(recorded.id(), afterDetail.recovery().version()))
            .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_RETRY_NOT_ALLOWED));
        String reason = "합성 환불·주문 불일치 확인";
        assertThatThrownBy(() -> recovery.prepareRefundConfirmation(recorded.id(), recorded.version(), reason, 9))
            .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED));
        assertThatThrownBy(() -> recovery.complete(recorded.id(), recorded.version(), reason, 9))
            .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_DECISION_NOT_ALLOWED));

        assertThat(read(source)).isEqualTo(recorded);
        Order after = orders.findById(before.id()).orElseThrow();
        assertThat(after.status()).isEqualTo(OrderStatus.PREPARING);
        assertThat(after.version()).isEqualTo(before.version() + 1);
        assertThat(jdbc.queryForList("select * from orders.order_status_history where order_id = ? order by id", before.id()))
            .isEqualTo(originalHistory);
        assertThat(jdbc.queryForObject("select count(*) from orders.claim_decision where claim_id = ?", Long.class, recorded.id())).isZero();
        assertThat(REQUESTS).containsExactly(SUCCEEDED.get(Long.toString(source.id())));
        assertThat(EXTERNAL_RECORDED).isEmpty();
        assertThat(RESTORES).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentRefundSuccessUsesOneClaimAndRestoresOnlyWhenOrderSettles(boolean orderMismatch) throws Exception {
        Claim source = seed();
        entered = new CountDownLatch(2);
        release = new CountDownLatch(1);
        releaseRefundReplay = new CountDownLatch(1);
        var first = CompletableFuture.supplyAsync(() -> pipeline.progress(source), THREADS);
        var second = CompletableFuture.supplyAsync(() -> pipeline.progress(source), THREADS);
        try {
            await(entered);
            if (orderMismatch) {
                // 두 환불 응답이 대기하는 동안 독립 커밋으로 기존 주문 불일치를 재현한다.
                tx().executeWithoutResult(status ->
                    assertThat(jdbc.update("update orders.orders set status = 'PREPARING', version = version + 1 where id = ?", source.orderId()))
                        .isEqualTo(1));
            }
            release.countDown();
            // 두 호출은 이미 진행 중이다. 선행 응답을 반영한 뒤 재생 응답을 보내 NOWAIT의 시간 제한에 의존하지 않는다.
            first.applyToEither(second, result -> result).get(15, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            releaseRefundReplay.countDown();
            CompletableFuture.allOf(first, second).get(15, TimeUnit.SECONDS);
        }

        Claim.Status expected = orderMismatch ? Claim.Status.RESTORATION_FAILED : Claim.Status.COMPLETED;
        assertThat(List.of(first.join().status(), second.join().status())).containsExactlyInAnyOrder(Claim.Status.REQUESTED, expected);
        Claim recorded = read(source);
        assertThat(recorded.status()).isEqualTo(expected);
        assertThat(recorded.hasRecordedRefund()).isTrue();
        assertThat(recorded.expectedRefund()).isEqualTo(source.expectedRefund());
        assertThat(recorded.nextAttemptAt()).isNull();
        Order order = orders.findById(source.orderId()).orElseThrow();
        if (orderMismatch) {
            assertThat(recorded.failureCode()).isEqualTo(Claim.ORDER_STATUS_UNEXPECTED);
            assertThat(order.status()).isEqualTo(OrderStatus.PREPARING);
            assertThat(claims.existsFulfillmentHoldingCancellation(order.id())).isTrue();
            assertThat(RESTORES).hasValue(0);
        } else {
            assertThat(order.status()).isEqualTo(OrderStatus.CANCELED);
            assertThat(claims.existsFulfillmentHoldingCancellation(order.id())).isFalse();
            assertThat(RESTORES).hasValue(1);
        }
        assertThat(SUCCEEDED).containsOnlyKeys(Long.toString(source.id()));
        String refund = SUCCEEDED.get(Long.toString(source.id()));
        assertThat(REQUESTS.stream().filter(request -> !request.startsWith("restore|"))).containsExactly(refund, refund);

        List<String> requests = List.copyOf(REQUESTS);
        assertThat(pipeline.progress(recorded)).isEqualTo(recorded);
        assertThat(read(source)).isEqualTo(recorded);
        assertThat(REQUESTS).containsExactlyElementsOf(requests);
    }

    @Test
    void failureThenSuccessKeepsSuccessAndOldFailureCannotChangeNewPhase() throws Exception {
        Claim source = seed(); entered = new CountDownLatch(1); release = new CountDownLatch(1);
        Future<Claim> work = THREADS.submit(() -> pipeline.progress(source));
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            // HTTP 대기 중 독립 TX에서 두 행 모두 NOWAIT 잠금 가능: 원격 I/O 동안 DB 잠금을 보유하지 않는다.
            tx().executeWithoutResult(status -> {
                claims.findByIdForUpdate(source.id()).orElseThrow();
                orders.findByIdAndMemberIdForUpdate(source.orderId(), 7).orElseThrow();
            });
            processor.recordAttemptFailure(source);
        } finally { release.countDown(); }
        assertThat(work.get(15, TimeUnit.SECONDS).status()).isEqualTo(Claim.Status.COMPLETED);
        Claim completed = read(source);
        processor.recordAttemptFailure(source);
        assertThat(read(source)).isEqualTo(completed);
        assertThat(RESTORES).hasValue(1);
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = {"REFUNDED", "RESTORATION_FAILED", "COMPLETED"})
    void alreadyAdvancedSuccessDoesNotReenterRestoration(Claim.Status target) throws Exception {
        Claim source = seed(); entered = new CountDownLatch(1); release = new CountDownLatch(1);
        Future<Claim> work = THREADS.submit(() -> pipeline.progress(source));
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            Claim confirmed = processor.recordRefund(source, CancellationStepOutcome.done());
            if (target != Claim.Status.REFUNDED) {
                processor.recordRestoration(confirmed, target == Claim.Status.COMPLETED
                    ? CancellationStepOutcome.done() : CancellationStepOutcome.failed("PRODUCT_028"));
            }
            processor.recordAttemptFailure(source);
        } finally { release.countDown(); }
        work.get(15, TimeUnit.SECONDS);
        assertThat(read(source).status()).isEqualTo(target);
        assertThat(RESTORES).hasValue(0);
    }

    @Test
    void anotherFailureCodeCannotDiscardKnownSuccess() throws Exception {
        Claim source = seed(); entered = new CountDownLatch(1); release = new CountDownLatch(1);
        Future<Claim> work = THREADS.submit(() -> pipeline.progress(source));
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            processor.recordRefund(source, CancellationStepOutcome.failed("PAYMENT_019"));
        } finally { release.countDown(); }
        assertThat(work.get(15, TimeUnit.SECONDS).status()).isEqualTo(Claim.Status.COMPLETED);
    }

    @Test
    void lockedBoundaryDoesNotReenterRestorationWhenAnotherWorkerWinsAfterBothCasConflicts() {
        Claim source = seed(); conflicts.set(2);
        beforeFallback = () -> {
            try { THREADS.submit(() -> processor.recordRefund(read(source), CancellationStepOutcome.done())).get(10, TimeUnit.SECONDS); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        };
        pipeline.progress(source);
        assertThat(read(source).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(RESTORES).hasValue(0);
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = {"REQUESTED", "REFUNDED"})
    void oldFailureCannotChangeNewLeaseOrPhase(Claim.Status phase) {
        Claim source = seed();
        Claim current = tx().execute(status -> claims.update(phase == Claim.Status.REQUESTED
            ? source.holdUntil(Instant.now().plusSeconds(60)) : source.markRefunded(Instant.now())));
        processor.recordAttemptFailure(source);
        assertThat(read(source)).isEqualTo(current);
    }

    @Test
    void responseLossUsesSameRemoteClaimAndNeverRetriesInsideOneFeignCall() {
        Claim source = seed(); DROP.set(true);
        assertThat(pipeline.progress(source).status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(REQUESTS).hasSize(1);
        assertThat(SUCCEEDED).hasSize(1);
        Claim current = read(source);
        assertThat(pipeline.progress(current).status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(REQUESTS.subList(0, 2)).containsExactly(REQUESTS.getFirst(), REQUESTS.getFirst());
        assertThat(SUCCEEDED).hasSize(1);
        assertThat(RESTORES).hasValue(1);
    }

    @Test
    void restorationResponseLossReplaysSameRestorationWithoutAnotherRefund() {
        Claim source = seed();
        DROP_RESTORATION_RESPONSE.set(true);

        Claim attempted = pipeline.progress(source);
        Claim pending = read(source);
        assertThat(attempted.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(pending.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(pending.version()).isEqualTo(attempted.version());
        assertThat(pending.attemptCount()).isEqualTo(1);
        assertThat(pending.nextAttemptAt()).isNotNull();
        Order settled = orders.findById(source.orderId()).orElseThrow();
        assertThat(settled.status()).isEqualTo(OrderStatus.CANCELED);

        String claimId = Long.toString(source.id());
        String refund = SUCCEEDED.get(claimId);
        assertThat(SUCCEEDED).containsOnlyKeys(claimId);
        assertThat(RESTORES).hasValue(1);
        assertThat(RESTORED).containsOnlyKeys(claimId);
        String restoration = RESTORED.get(claimId);
        var request = JSON.readTree(restoration);
        assertThat(request.path("reservationId").asLong()).isEqualTo(settled.stockReservationId());
        assertThat(request.path("reason").asText()).isEqualTo("CANCELLATION");
        var items = request.path("items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).path("skuId").asLong()).isEqualTo(101L);
        assertThat(items.get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(REQUESTS).containsExactly(refund, "restore|" + restoration);

        Claim completed = pipeline.progress(processor.hold(pending));
        assertThat(completed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(read(source)).isEqualTo(completed);
        assertThat(orders.findById(source.orderId()).orElseThrow().version()).isEqualTo(settled.version());
        assertThat(RESTORES).hasValue(2);
        assertThat(RESTORED).containsOnlyKeys(claimId).containsEntry(claimId, restoration);
        assertThat(REQUESTS).containsExactly(refund, "restore|" + restoration, "restore|" + restoration);
    }

    enum Failure { FLUSH, COMMIT }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void fallbackFlushOrCommitFailureRollsBackBothRowsThenSameRemoteSuccessCanBeRecovered(Failure failure) {
        Claim source = seed(); conflicts.set(2);
        failCommit.set(failure == Failure.COMMIT); failFlush.set(failure == Failure.FLUSH);
        assertUnavailable(() -> pipeline.progress(source));
        assertThat(read(source).status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(RESTORES).hasValue(0);
        assertThat(SUCCEEDED).hasSize(1);
        assertThat(pipeline.progress(read(source)).status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(SUCCEEDED).hasSize(1);
    }

    @Test
    void postCommitObservationFailurePreservesSuccessAndNextRestorationDoesNotRefundAgain() {
        Claim source = seed(); conflicts.set(2); failAfterCommit.set(true);
        // 실제 DB commit 뒤 afterCommit 관측 예외를 모의한다. DB wire의 COMMIT 응답 유실 실증은 아니다.
        assertUnavailable(() -> pipeline.progress(source));
        assertThat(read(source).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(RESTORES).hasValue(0);
        Claim held = processor.hold(read(source));
        assertThat(pipeline.progress(held).status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(REQUESTS.stream().filter(request -> !request.startsWith("restore|")).count()).isEqualTo(1);
        assertThat(RESTORES).hasValue(1);
    }

    @ParameterizedTest
    @EnumSource(value = Claim.Status.class, names = {"REQUESTED", "REFUNDED"})
    void fallbackClaimOrOrderNowaitConflictIsExplicitWithoutPartialUpdate(Claim.Status lockTarget) throws Exception {
        Claim source = seed(); conflicts.set(2);
        CountDownLatch locked = new CountDownLatch(1), unlock = new CountDownLatch(1);
        AtomicReference<Future<?>> locker = new AtomicReference<>();
        beforeFallback = () -> {
            locker.set(THREADS.submit(() -> tx().executeWithoutResult(status -> {
                if (lockTarget == Claim.Status.REQUESTED) { claims.findByIdForUpdate(source.id()).orElseThrow(); }
                else { orders.findByIdAndMemberIdForUpdate(source.orderId(), 7).orElseThrow(); }
                locked.countDown(); await(unlock);
            })));
            await(locked);
        };
        try {
            OrderException failure = assertUnavailable(() -> pipeline.progress(source));
            Throwable cause = failure;
            while (cause != null && !(cause instanceof java.sql.SQLException)) { cause = cause.getCause(); }
            assertThat(cause).isInstanceOfSatisfying(java.sql.SQLException.class,
                sql -> assertThat(sql.getSQLState()).isEqualTo("55P03"));
        }
        finally { unlock.countDown(); if (locker.get() != null) { locker.get().get(10, TimeUnit.SECONDS); } }
        assertThat(read(source).status()).isEqualTo(Claim.Status.REQUESTED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(RESTORES).hasValue(0);
    }

    @Test
    void lockedRefreshSeesLatestVersionAndRejectsChangedFingerprint() throws Exception {
        Claim source = seed();
        assertThatThrownBy(() -> claims.update(source)).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThatThrownBy(() -> claims.findByIdForUpdate(source.id())).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        tx().executeWithoutResult(status -> {
            entityManager.find(com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimEntity.class, source.id());
            try { THREADS.submit(() -> tx().executeWithoutResult(other -> claims.update(source.holdUntil(Instant.now())))).get(10, TimeUnit.SECONDS); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
            assertThat(claims.findByIdForUpdate(source.id()).orElseThrow().version()).isEqualTo(source.version() + 1);
        });
        Claim changed = new Claim(source.id(), source.orderId(), source.requestKey(), source.type(), source.status(), source.expectedRefund(), 78L,
            source.attemptCount(), source.nextAttemptAt(), source.failureCode(), source.items(), source.requestedAt(), source.version());
        assertThatThrownBy(() -> processor.recordConfirmedRefundWithLock(changed)).isInstanceOf(IllegalStateException.class);
        assertThat(read(source).status()).isEqualTo(Claim.Status.REQUESTED);
    }

    // ---- #684 PR-2 — tx2 · 수동 확정의 주문 NOWAIT 잠금, 부분 취소 뒤 남은 수량 전체 취소 ----

    @Test
    void refundRecordingThatLosesOrderLockIs503AndSameClaimCompletesAfterUnlock() throws Exception {
        Claim source = seed(); entered = new CountDownLatch(1); release = new CountDownLatch(1);
        CountDownLatch locked = new CountDownLatch(1), unlock = new CountDownLatch(1);
        Future<Claim> work = THREADS.submit(() -> pipeline.progress(source));
        Future<?> locker = null;
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            // 환불 응답을 기다리는 동안 다른 TX 가 주문 행을 쥔다 — tx2 의 주문 NOWAIT 잠금이 진다
            locker = THREADS.submit(() -> tx().executeWithoutResult(status -> {
                orders.findByIdAndMemberIdForUpdate(source.orderId(), 7).orElseThrow();
                locked.countDown(); await(unlock);
            }));
            await(locked);
        } finally { release.countDown(); }
        try {
            OrderException failure = assertUnavailable(() -> {
                try { work.get(15, TimeUnit.SECONDS); } catch (ExecutionException wrapped) { throw wrapped.getCause(); }
            });
            Throwable cause = failure;
            while (cause != null && !(cause instanceof java.sql.SQLException)) { cause = cause.getCause(); }
            assertThat(cause).isInstanceOfSatisfying(java.sql.SQLException.class, sql -> assertThat(sql.getSQLState()).isEqualTo("55P03"));
            assertThat(read(source).status()).isEqualTo(Claim.Status.REQUESTED);
            assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        } finally { unlock.countDown(); if (locker != null) { locker.get(10, TimeUnit.SECONDS); } }
        assertThat(RESTORES).hasValue(0);
        // 잠금이 풀린 뒤 같은 클레임으로 다시 보낸다 — payment 는 같은 claimId 의 성공을 기억하고 있다
        assertThat(pipeline.progress(read(source)).status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(SUCCEEDED).hasSize(1);
        assertThat(REQUESTS.stream().filter(request -> !request.startsWith("restore|")).distinct()).hasSize(1);
        assertThat(RESTORES).hasValue(1);
    }

    @Test
    void fullCancellationAfterSettledPartialRefundsOnlyRemainderAndCancels() {
        long id = IDS.incrementAndGet();
        // A 40,000 × 1 · B 10,000 × 2 = 60,000 무료배송. A 부분 취소 37,000(남은 B 20,000 에 배송비 3,000 재부과) 뒤 전체 취소는 B × 2 · 23,000 이다
        Order placed = Order.place(id, 7, domesticQuote(quoteLine(101, 40_000, 1), quoteLine(102, 10_000, 2)), IDS::incrementAndGet, address("KR"),
            IDS.incrementAndGet(), NOW);
        tx().executeWithoutResult(status -> {
            orders.insert(placed, OrderStatusHistory.created(IDS.incrementAndGet(), placed));
            jdbc.update("update orders.orders set status='PAID', version=version+1 where id=?", id);
            entityManager.clear();
            Order paid = orders.findById(id).orElseThrow();
            payments.insert(OrderPayment.paid(IDS.incrementAndGet(), paid, 77, paid.quote().totalAmount(), NOW, UUID.randomUUID()));
            Claim partial = claims.insert(Claim.requestCancellation(IDS.incrementAndGet(), paid, UUID.randomUUID(), Map.of(paid.itemIds().get(0), 1), 77,
                krw(37_000), OrderCancelReason.OTHER, IDS::incrementAndGet, NOW, Duration.ofMinutes(2)));
            claims.update(claims.update(partial.markRefunded(NOW)).complete());
        });

        Claim remainder = processor.request(7, id, OrderCancelReason.OTHER).claim();
        Claim progressed = pipeline.progress(remainder);

        assertThat(remainder.expectedRefund()).isEqualTo(krw(23_000));
        assertThat(remainder.requestKey()).isEqualTo(Claim.cancellationRequestKey(id));
        assertThat(progressed.status()).isEqualTo(Claim.Status.COMPLETED);
        assertThat(orders.findById(id).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(REQUESTS.stream().filter(request -> !request.startsWith("restore|")).toList()).singleElement()
            .satisfies(request -> assertThat(JSON.readTree(request.substring(request.lastIndexOf('|') + 1)).path("amount").asLong()).isEqualTo(23_000));
        String restore = REQUESTS.stream().filter(request -> request.startsWith("restore|")).findFirst().orElseThrow();
        var items = JSON.readTree(restore.substring("restore|".length())).path("items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).path("skuId").asText()).isEqualTo("102");
        assertThat(items.get(0).path("quantity").asInt()).isEqualTo(2);
    }

    /**
     * #693 — 수동 환불 확정은 tx1(자격) → payment 외부 확인 환불 기록(루프백 HTTP, 트랜잭션 밖) → tx2(주문 NOWAIT 잠금 · 확정) 순이다. payment 에 기록된 뒤 tx2 가 주문 잠금에서
     * 지면 409 037 이고 order 는 그대로다. 같은 화면 버전으로 다시 하면 payment 는 PG 재조회 없이 같은 기록(CLAIM_ALREADY_RECORDED)으로 답하고(호출 2회 · 기록 1건) 확정이 끝난다.
     * 순서는 Facade(Propagation.NEVER)와 같게 이 시험이 직접 잇는다 — 이 컨텍스트에는 어드민 Facade · Presenter 빈이 없다.
     */
    @Test
    void adminRefundConfirmationRecordedInPaymentThenLosesOrderLockIs409AndSameVersionRetryConverges() throws Exception {
        Claim source = seed();
        Claim failed = tx().execute(status -> claims.update(source.failRefund("PAYMENT_019")));
        ClaimRefundConfirmationPaymentProcessor paymentRecord = paymentRecord(paymentCancelPort, false);
        String reason = "결제 관리 화면에서 취소 완료 확인";
        ClaimRefundConfirmationInfo recordedPg = ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.PG, null);
        CountDownLatch locked = new CountDownLatch(1), unlock = new CountDownLatch(1);
        Future<?> locker = THREADS.submit(() -> tx().executeWithoutResult(status -> {
            orders.findByIdAndMemberIdForUpdate(source.orderId(), 7).orElseThrow();
            locked.countDown(); await(unlock);
        }));
        try {
            await(locked);
            // tx1 은 잠그지 않고 읽기만 해 다른 TX 의 주문 잠금과 겹쳐도 지나간다
            Claim eligible = recovery.prepareRefundConfirmation(failed.id(), failed.version(), reason, 9);
            assertThat(paymentRecord.recordExternalRefund(eligible, ManualRefundChannel.PG, null)).isEqualTo(recordedPg);
            assertThatThrownBy(() -> recovery.confirmRefund(failed.id(), failed.version(), reason, 9))
                .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED));
        } finally { unlock.countDown(); locker.get(10, TimeUnit.SECONDS); }
        Claim unchanged = read(source);
        assertThat(unchanged.status()).isEqualTo(Claim.Status.REFUND_FAILED);
        assertThat(unchanged.version()).isEqualTo(failed.version());
        assertThat(unchanged.decision()).isNull();
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
        assertThat(EXTERNAL_RECORDED).hasSize(1);
        // 잠금이 풀린 뒤 같은 화면 버전으로 다시 확정한다 — payment 는 같은 기록으로 답하고 order 는 취소 완료다
        Claim again = recovery.prepareRefundConfirmation(failed.id(), failed.version(), reason, 9);
        assertThat(paymentRecord.recordExternalRefund(again, ManualRefundChannel.PG, null)).isEqualTo(recordedPg);
        assertThat(recovery.confirmRefund(failed.id(), failed.version(), reason, 9).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(orders.findById(source.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        List<String> externalCalls = REQUESTS.stream().filter(request -> request.startsWith("external|")).toList();
        assertThat(externalCalls).hasSize(2).containsOnly(externalCalls.getFirst());
        assertThat(EXTERNAL_RECORDED).hasSize(1);
        // 본문은 클레임에 저장된 주문 · 환불액 · 통화와 신고 경로다(다시 계산하지 않는다). 결제사 취소(cancellations 본 경로)는 부르지 않는다
        var body = JSON.readTree(externalCalls.getFirst().substring(externalCalls.getFirst().lastIndexOf('|') + 1));
        assertThat(body.path("orderId").asLong()).isEqualTo(source.orderId());
        assertThat(body.path("amount").asLong()).isEqualTo(source.expectedRefund().amount());
        assertThat(body.path("currency").asText()).isEqualTo("KRW");
        assertThat(body.path("channel").asText()).isEqualTo("PG");
        assertThat(REQUESTS).allSatisfy(request -> assertThat(request).startsWith("external|"));
    }

    // ---- #879 — 대조 불가 결제를 근거로 기록한 뒤 order 가 확정하지 못했을 때의 수렴 ----

    /** 다시 확정할 때 보내는 근거 — 같은 값 · 비움 · 같은 값이지만 그 사이 플래그가 꺼짐. */
    enum RetryEvidence { SAME, EMPTY, FLAG_TURNED_OFF }

    private static final String UNRECONCILED_REASON = "합성 사유: 결제사 밖으로 환불함";
    private static final long ADMIN = 9;
    private static final UnreconciledRefundEvidence EVIDENCE =
        new UnreconciledRefundEvidence(ADMIN, UNRECONCILED_REASON, LocalDate.of(2000, 1, 2), "SYNTH-TRANSFER-01");

    private static ClaimRefundConfirmationPaymentProcessor paymentRecord(PaymentCancelPort port, boolean unreconciledRefundEnabled) {
        return new ClaimRefundConfirmationPaymentProcessor(port, new ClaimUnreconciledRefundProperties(unreconciledRefundEnabled));
    }

    /** Facade 와 같은 순서 — tx1(자격) → payment 기록(트랜잭션 밖) → tx2(확정). */
    private Claim confirm(Claim failed, ClaimRefundConfirmationPaymentProcessor paymentRecord, UnreconciledRefundEvidence evidence) {
        Claim eligible = recovery.prepareRefundConfirmation(failed.id(), failed.version(), UNRECONCILED_REASON, ADMIN);
        assertThat(paymentRecord.recordExternalRefund(eligible, ManualRefundChannel.OFF_PG, evidence))
            .isEqualTo(ClaimRefundConfirmationInfo.recorded(ManualRefundChannel.OFF_PG, false));
        return recovery.confirmRefund(failed.id(), failed.version(), UNRECONCILED_REASON, ADMIN);
    }

    private void assertStillRefundFailed(Claim failed) {
        Claim unchanged = read(failed);
        assertThat(unchanged.status()).isEqualTo(Claim.Status.REFUND_FAILED);
        assertThat(unchanged.version()).isEqualTo(failed.version());
        assertThat(unchanged.decision()).isNull();
        assertThat(orders.findById(failed.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCEL_REQUESTED);
    }

    private void retryConverges(Claim failed, RetryEvidence retry) {
        Claim refunded = confirm(failed, paymentRecord(paymentCancelPort, retry != RetryEvidence.FLAG_TURNED_OFF), retry == RetryEvidence.EMPTY ? null : EVIDENCE);

        assertThat(refunded.status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(orders.findById(failed.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
        assertThat(EVIDENCE_RECORDED).as("payment 의 근거 기록은 하나다").containsOnlyKeys(Long.toString(failed.id()))
            .containsValue("2000-01-02|SYNTH-TRANSFER-01");
        List<String> calls = REQUESTS.stream().filter(request -> request.startsWith("external|")).toList();
        assertThat(calls).hasSize(2).hasSameSizeAs(REQUESTS);
        assertThat(calls.getFirst()).contains("\"refundedOn\":\"2000-01-02\"", "\"transferReference\":\"SYNTH-TRANSFER-01\"", "\"actorId\":9", UNRECONCILED_REASON);
        if (retry == RetryEvidence.SAME) {
            assertThat(calls.getLast()).isEqualTo(calls.getFirst());
        } else {
            assertThat(calls.getLast()).doesNotContain("refundedOn", "transferReference", "actorId", "reason");
        }
    }

    @ParameterizedTest
    @EnumSource(RetryEvidence.class)
    void unreconciledRefundRecordedThenLosesOrderLockIs409AndRetryConverges(RetryEvidence retry) throws Exception {
        UNRECONCILABLE.set(true);
        Claim source = seed();
        Claim failed = tx().execute(status -> claims.update(source.failRefund("PAYMENT_019")));
        CountDownLatch locked = new CountDownLatch(1), unlock = new CountDownLatch(1);
        Future<?> locker = THREADS.submit(() -> tx().executeWithoutResult(status -> {
            orders.findByIdAndMemberIdForUpdate(source.orderId(), 7).orElseThrow();
            locked.countDown(); await(unlock);
        }));
        try {
            await(locked);
            assertThatThrownBy(() -> confirm(failed, paymentRecord(paymentCancelPort, true), EVIDENCE))
                .isInstanceOfSatisfying(OrderException.class, error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.CLAIM_CONCURRENTLY_CHANGED));
        } finally { unlock.countDown(); locker.get(10, TimeUnit.SECONDS); }
        assertStillRefundFailed(failed);
        assertThat(EVIDENCE_RECORDED).hasSize(1);

        retryConverges(failed, retry);
    }

    /** read timeout(503 063)은 "기록 안 됨"이 아니다 — payment 는 응답 전에 커밋했고, 다시 확정하면 같은 기록으로 끝난다. */
    @ParameterizedTest
    @EnumSource(RetryEvidence.class)
    void unreconciledRefundTimeoutIs503AndRetryConverges(RetryEvidence retry) {
        UNRECONCILABLE.set(true);
        Claim source = seed();
        Claim failed = tx().execute(status -> claims.update(source.failRefund("PAYMENT_019")));
        releaseExternalResponse = new CountDownLatch(1);
        try {
            assertThatThrownBy(() -> confirm(failed, paymentRecord(HttpClients.payment(500), true), EVIDENCE)).isInstanceOfSatisfying(OrderException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_CHECK_UNAVAILABLE));
        } finally { releaseExternalResponse.countDown(); }
        assertStillRefundFailed(failed);
        assertThat(EVIDENCE_RECORDED).as("order 가 시간 초과로 끝났어도 payment 에는 기록돼 있다").hasSize(1);

        retryConverges(failed, retry);
    }

    @Test
    void unreconciledRefundRetryWithDifferentEvidenceIsRefusedUntilOriginalOrEmptyValues() {
        UNRECONCILABLE.set(true);
        Claim source = seed();
        Claim failed = tx().execute(status -> claims.update(source.failRefund("PAYMENT_019")));
        ClaimRefundConfirmationPaymentProcessor paymentRecord = paymentRecord(paymentCancelPort, true);
        // 근거가 없으면 대조 불가 결제는 기록되지 않는다 — 409 062 가 무엇을 입력할지 안내한다
        assertThatThrownBy(() -> confirm(failed, paymentRecord, null)).isInstanceOfSatisfying(OrderException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);
            assertThat(error.getMessage()).contains("환불일과 이체 확인번호를 함께 입력");
        });
        assertThat(EVIDENCE_RECORDED).isEmpty();
        // payment 에는 기록됐지만 order 는 확정하지 못한 채 끝난 상태를 만든다
        paymentRecord.recordExternalRefund(failed, ManualRefundChannel.OFF_PG, EVIDENCE);

        UnreconciledRefundEvidence different = new UnreconciledRefundEvidence(ADMIN, UNRECONCILED_REASON, LocalDate.of(2000, 1, 3), "SYNTH-TRANSFER-02");
        assertThatThrownBy(() -> confirm(failed, paymentRecord, different)).isInstanceOfSatisfying(OrderException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(OrderErrorCode.REFUND_CONFIRMATION_UNVERIFIED);
            assertThat(error.getMessage()).contains("이중 환불인지 먼저 확인", "처음 입력한 값으로", "모두 비우고").doesNotContain("SYNTH-TRANSFER");
        });
        assertStillRefundFailed(failed);
        assertThat(EVIDENCE_RECORDED).containsValue("2000-01-02|SYNTH-TRANSFER-01");

        assertThat(confirm(failed, paymentRecord, null).status()).isEqualTo(Claim.Status.REFUNDED);
        assertThat(orders.findById(failed.orderId()).orElseThrow().status()).isEqualTo(OrderStatus.CANCELED);
    }

    /** #879 계약의 대조 불가 결제 — 근거 없는 첫 요청은 기록하지 않고, 기록 뒤에는 환불일 · 이체 확인번호가 다를 때만 거절한다. */
    private static String unreconcilableExternalRefund(String paymentId, String claimId, tools.jackson.databind.JsonNode body) {
        String evidence = body.has("refundedOn") ? body.path("refundedOn").asText() + "|" + body.path("transferReference").asText() : null;
        String stored = evidence == null ? EVIDENCE_RECORDED.get(claimId) : EVIDENCE_RECORDED.putIfAbsent(claimId, evidence);
        String result;
        if (stored == null) {
            result = evidence == null ? "\"UNCONFIRMED\",\"reason\":\"PG_CHECK_UNSUPPORTED\",\"channel\":null,\"pgReconciled\":null"
                : "\"RECORDED\",\"reason\":\"UNRECONCILED_EVIDENCE\",\"channel\":\"OFF_PG\",\"pgReconciled\":false";
        } else if (evidence != null && !evidence.equals(stored)) {
            result = "\"UNCONFIRMED\",\"reason\":\"EVIDENCE_CONFLICT\",\"channel\":null,\"pgReconciled\":null";
        } else {
            result = "\"RECORDED\",\"reason\":\"CLAIM_ALREADY_RECORDED\",\"channel\":\"OFF_PG\",\"pgReconciled\":false";
        }
        return "{\"paymentId\":\"" + paymentId + "\",\"claimId\":\"" + claimId + "\",\"outcome\":" + result + "}";
    }

    private static OrderException assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        AtomicReference<OrderException> failure = new AtomicReference<>();
        assertThatThrownBy(action).isInstanceOfSatisfying(OrderException.class, caught -> {
            assertThat(caught.getErrorCode()).isEqualTo(OrderErrorCode.CANCELLATION_REFUND_RECORDING_UNAVAILABLE);
            failure.set(caught);
        });
        return failure.get();
    }
    private static void await(CountDownLatch latch) {
        try { if (!latch.await(10, TimeUnit.SECONDS)) { throw new IllegalStateException("latch timeout"); } }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IllegalStateException(failure); }
    }

    private static synchronized HttpServer server() {
        if (server != null) { return server; }
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/", exchange -> {
                var body = JSON.readTree(exchange.getRequestBody());
                String response;
                boolean dropResponse = false;
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/external-refund") && UNRECONCILABLE.get()) {
                    String[] segments = path.split("/");
                    REQUESTS.add("external|" + path + "|" + body);
                    response = unreconcilableExternalRefund(segments[4], segments[6], body);
                    await(releaseExternalResponse);
                } else if (path.endsWith("/external-refund")) {
                    // #693 fake payment 원장 — 같은 claimId 의 첫 기록만 남기고(PG_VERIFIED), 다시 오면 같은 본문인지 보고 기록된 경로로 답한다(CLAIM_ALREADY_RECORDED)
                    String[] segments = path.split("/");
                    String paymentId = segments[4], claimId = segments[6];
                    String fingerprint = path + "|" + body;
                    REQUESTS.add("external|" + fingerprint);
                    String first = EXTERNAL_RECORDED.putIfAbsent(claimId, fingerprint);
                    assertThat(first == null ? fingerprint : first).isEqualTo(fingerprint);
                    response = "{\"paymentId\":\"" + paymentId + "\",\"claimId\":\"" + claimId + "\",\"outcome\":\"RECORDED\",\"reason\":\""
                        + (first == null ? "PG_VERIFIED" : "CLAIM_ALREADY_RECORDED") + "\",\"channel\":\"" + body.path("channel").asText() + "\"}";
                } else if (path.contains("payments")) {
                    String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                    String fingerprint = exchange.getRequestURI() + "|" + key + "|" + body;
                    REQUESTS.add(fingerprint);
                    assertThat(key).isEqualTo(body.path("claimId").asText());
                    String stored = SUCCEEDED.putIfAbsent(key, fingerprint);
                    assertThat(stored == null ? fingerprint : stored).isEqualTo(fingerprint);
                    entered.countDown(); await(release);
                    if (stored != null) {
                        await(releaseRefundReplay);
                    }
                    dropResponse = DROP.getAndSet(false);
                    response = "{\"paymentId\":\"77\",\"claimId\":\"" + key + "\",\"status\":\"CANCELED\",\"canceledAmount\":" + body.path("amount").asLong() + "}";
                } else {
                    RESTORES.incrementAndGet();
                    String fingerprint = body.toString();
                    REQUESTS.add("restore|" + fingerprint);
                    String stored = RESTORED.putIfAbsent(body.path("claimId").asText(), fingerprint);
                    assertThat(stored == null ? fingerprint : stored).isEqualTo(fingerprint);
                    dropResponse = DROP_RESTORATION_RESPONSE.getAndSet(false);
                    String items = java.util.stream.StreamSupport.stream(body.path("items").spliterator(), false)
                        .map(item -> "{\"skuId\":\"" + item.path("skuId").asText() + "\",\"quantity\":" + item.path("quantity").asInt() + ",\"restored\":true}")
                        .collect(java.util.stream.Collectors.joining(",", "[", "]"));
                    response = "{\"restorationId\":\"1\",\"claimId\":\"" + body.path("claimId").asText() + "\",\"reservationId\":\""
                        + body.path("reservationId").asText() + "\",\"reason\":\"CANCELLATION\",\"items\":" + items + "}";
                }
                if (dropResponse) {
                    // 원장은 성공을 보존하고 응답 본문만 끊어 JDK의 헤더 전 EOF 재전송과 구분한다.
                    exchange.sendResponseHeaders(200, 100);
                    exchange.getResponseBody().write('{');
                    exchange.close();
                    return;
                }
                byte[] bytes = ("{\"dataHeader\":{\"success\":true,\"resultCode\":null,\"resultMessage\":null,\"fieldErrors\":null},\"dataBody\":"
                    + response + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (var output = exchange.getResponseBody()) { output.write(bytes); }
            });
            server.setExecutor(THREADS); server.start(); return server;
        } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }

    @AfterAll static void stop() { if (server != null) { server.stop(0); } THREADS.shutdownNow(); }

    @TestConfiguration
    static class HttpClients {
        private static <T> T client(Class<T> type) {
            return client(type, 10_000);
        }
        private static <T> T client(Class<T> type, long readTimeoutMillis) {
            return Feign.builder().contract(new SpringMvcContract()).retryer(Retryer.NEVER_RETRY)
                .options(new Request.Options(1, TimeUnit.SECONDS, readTimeoutMillis, TimeUnit.MILLISECONDS, true))
                .encoder((body, bodyType, template) -> template.body(JSON.writeValueAsBytes(body), StandardCharsets.UTF_8))
                .decoder((response, bodyType) -> JSON.readValue(response.body().asInputStream(), JSON.constructType(bodyType)))
                .target(type, "http://127.0.0.1:" + server().getAddress().getPort());
        }
        @Bean @Primary PaymentCancelPort httpPayment() {
            return payment(10_000);
        }
        static PaymentCancelPort payment(long readTimeoutMillis) {
            return new PaymentCancelClientAdapter(client(PaymentCancelClient.class, readTimeoutMillis), new PaymentCancelInternalResponseSupport(
                CircuitBreakerRegistry.ofDefaults(), JSON), new PaymentCancelVoidInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), JSON),
                new PaymentExternalRefundInternalResponseSupport(CircuitBreakerRegistry.ofDefaults(), JSON));
        }
        @Bean @Primary StockRestorationPort httpRestoration() {
            return new StockRestorationClientAdapter(client(StockRestorationClient.class), new StockReservationInternalResponseSupport(
                CircuitBreakerRegistry.ofDefaults(), JSON));
        }
    }
}
