package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.support.OrderPaymentConsumerContract;
import com.commercefoundry.domainlayer.order.application.command.PaymentApprovalCommand;
import com.commercefoundry.domainlayer.order.application.service.processor.PaymentRestorationSweepProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import com.commercefoundry.domainlayer.order.application.exception.StockReservationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.commercefoundry.domainlayer.order.application.model.StockConfirmation;
import com.commercefoundry.domainlayer.order.application.model.VerifiedPayment;
import com.commercefoundry.domainlayer.order.application.port.out.query.PaymentQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.StockConfirmationQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.messaging.support.MessagingKafkaContainers;
import com.commercefoundry.domainlayer.order.adapter.in.event.PaymentApprovedEventListener;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.domainlayer.order.adapter.in.scheduler.OrderPaymentRestorationSweepScheduler;
import com.commercefoundry.domainlayer.order.application.port.in.PaymentRestorationSweepUseCase;
import com.commercefoundry.global.config.OrderPaymentRestorationLock;
import com.commercefoundry.global.config.OrderPaymentRestorationLockConfig;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import static org.awaitility.Awaitility.await;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"})
@Import(OrderPaymentConsumerH2Test.Config.class)
class OrderPaymentConsumerPostgresTest extends OrderPaymentConsumerContract {
    private static final AtomicLong IDS = new AtomicLong(70_000_000);
    @MockitoSpyBean OrderPaymentRepositoryAdapter paymentWrites;
    @Autowired PaymentRestorationSweepProcessor sweepProcessor;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void workInsertOrDeferredCommitFailureRollsBackBothIntentsBeforeRemoteRestoration(boolean deferred) {
        PaymentApprovalCommand command = arrange(OrderStatus.CANCELED);
        long reservation = jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, command.orderId());
        try {
            installFailure(command, deferred, false);
            var failure = org.assertj.core.api.Assertions.catchThrowable(() -> facade.approve(command));
            assertThat(failure).isInstanceOf(RuntimeException.class);
            if (deferred) { assertThat(sqlState(failure)).isEqualTo("P0001"); }
            JdbcTemplate fresh = freshJdbc();
            assertThat(fresh.queryForObject("select count(*) from orders.order_payment where payment_id=?", Long.class, command.paymentId())).isZero();
            assertThat(fresh.queryForObject("select count(*) from orders.order_stock_restoration where payment_id=?", Long.class, command.paymentId())).isZero();
            assertThat(fresh.queryForObject("select count(*) from orders.processed_event where event_id=?", Long.class, command.eventId())).isZero();
            assertThat(fresh.queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(command.orderId()))).isZero();
            verifyNoInteractions(restorations);
        } finally {
            removeFailure(command, deferred);
        }
        facade.approve(command);
        assertWork(payments.findByPaymentId(command.paymentId()).orElseThrow(), "RESTORED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restore200ThenCompletionRollbackOrCommitFailureRedeliversSameClaimAtomically(boolean deferred) {
        PaymentApprovalCommand command = arrange(OrderStatus.CANCELED);
        long reservation = jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, command.orderId());
        var appliedClaims = new java.util.HashSet<Long>();
        AtomicInteger requests = new AtomicInteger();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            requests.incrementAndGet();
            appliedClaims.add(invocation.getArgument(0));
            return null;
        }).when(restorations).restoreCancellation(anyLong(), anyLong(), any());
        try {
            installFailure(command, deferred, true);
            var failure = org.assertj.core.api.Assertions.catchThrowable(() -> facade.approve(command));
            assertThat(failure).isInstanceOf(RuntimeException.class);
            if (deferred) { assertThat(sqlState(failure)).isEqualTo("P0001"); }
            JdbcTemplate fresh = freshJdbc();
            assertThat(fresh.queryForObject("select restored_at from orders.order_payment where payment_id=?", Object.class, command.paymentId())).isNull();
            assertThat(fresh.queryForObject("select status from orders.order_stock_restoration where payment_id=?", String.class, command.paymentId()))
                .isEqualTo("RESTORE_PENDING");
            assertThat(fresh.queryForObject("select count(*) from orders.processed_event where event_id=?", Long.class, command.eventId())).isZero();
            assertThat(fresh.queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(command.orderId()))).isZero();
            assertThat(requests).hasValue(1);
        } finally {
            removeFailure(command, deferred);
        }
        OrderPayment pending = payments.findByPaymentId(command.paymentId()).orElseThrow();
        assertThat(appliedClaims).containsExactly(pending.restorationClaimId());
        assertWork(pending, "RESTORE_PENDING");
        facade.approve(command);
        assertThat(requests).hasValue(2);
        assertThat(appliedClaims).containsExactly(pending.restorationClaimId());
        assertWork(payments.findByPaymentId(command.paymentId()).orElseThrow(), "RESTORED");
        assertThat(freshJdbc().queryForObject("select count(*) from orders.processed_event where event_id=?", Long.class, command.eventId())).isEqualTo(1);
        assertThat(freshJdbc().queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(command.orderId())))
            .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void independentCompletionTransactionsHaveOneReplyWinnerOrZeroForFullyCanceled(boolean fullyCanceled) throws Exception {
        PaymentApprovalCommand command = arrange(OrderStatus.CANCELED);
        long reservation = jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
        var payment = new VerifiedPayment(command.paymentId(), command.orderId(), command.memberId(), command.amount(), NOW,
            fullyCanceled ? "CANCELED" : "DONE");
        OrderPayment pending = processor.complete(command, payment, StockConfirmation.confirmed(reservation)).orElseThrow().orderPayment();
        CountDownLatch started = new CountDownLatch(2);
        // 설정 시에만 MANDATORY 프록시를 우회한다. 실제 Processor 호출은 기존 트랜잭션 프록시를 통과한다.
        OrderPaymentRepositoryAdapter target = AopTestUtils.getUltimateTargetObject(paymentWrites);
        assertThat(mockingDetails(target).isSpy()).isTrue();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            started.countDown();
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(target).markRestored(eq(pending.id()), any());
        UUID otherEvent = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> processor.completeRestoration(command.eventId(), pending, payment));
            var second = executor.submit(() -> processor.completeRestoration(otherEvent, pending, payment));
            first.get(20, TimeUnit.SECONDS);
            second.get(20, TimeUnit.SECONDS);
        }
        assertWork(payments.findByPaymentId(command.paymentId()).orElseThrow(), "RESTORED");
        assertThat(freshJdbc().queryForObject("select count(*) from orders.processed_event where event_id in (?,?)", Long.class,
            command.eventId(), otherEvent)).isEqualTo(2);
        assertThat(freshJdbc().queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(command.orderId())))
            .isEqualTo(fullyCanceled ? 0 : 1);
    }

    @Test
    void abandonedConfirmationFencesStalePaidAndRecoversWithoutAnotherPaymentReply() throws Exception {
        var losing = arrange(OrderStatus.PENDING_PAYMENT);
        long reservation = originalReservation(losing);
        var entered = new CountDownLatch(1);
        var confirmed = new CountDownLatch(1);
        when(stock.confirm(reservation)).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(workLedger.findByReservationId(reservation).orElseThrow().origin().name()).isEqualTo("CONFIRMATION_ATTEMPT");
            entered.countDown();
            awaitLatch(confirmed);
            return new StockConfirmationQueryResult(reservation, losing.orderId());
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var inFlight = executor.submit(() -> facade.approve(losing));
            try {
                awaitLatch(entered);
                long claim = workLedger.findByReservationId(reservation).orElseThrow().claimId();
                processor.complete(losing, verified(losing), StockConfirmation.stockUnavailable());
                makeDue(claim);
                sweepBatch();
                assertThat(workLedger.findByClaimId(claim).orElseThrow().origin().name()).isEqualTo("ABANDONED_CONFIRMATION");
                verify(stock, never()).release(reservation, losing.orderId());

                var stale = new PaymentApprovalCommand(UUID.randomUUID(), IDS.incrementAndGet(), losing.orderId(), losing.memberId(),
                    losing.amount(), NOW, "CARD");
                assertThat(processor.prepareConfirmation(verified(stale), reservation, stale.eventId())).isFalse();
                processor.complete(stale, verified(stale), StockConfirmation.confirmed(reservation));
                assertThat(payments.findPaidByOrderId(losing.orderId())).isEmpty();
            } finally {
                confirmed.countDown();
            }
            inFlight.get(20, TimeUnit.SECONDS);
        }
        long claim = workLedger.findByReservationId(reservation).orElseThrow().claimId();
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, losing.orderId());
        makeDue(claim);
        sweepBatch();
        var restored = workLedger.findByClaimId(claim).orElseThrow();
        assertThat(restored.status().name()).isEqualTo("RESTORED");
        verify(restorations).restoreCancellation(claim, reservation, new java.util.TreeMap<>(Map.of(101L, 1)));
        assertThat(payments.findByPaymentId(losing.paymentId()).orElseThrow().restoredAt()).isNull();
        assertThat(jdbc.queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(losing.orderId())))
            .isEqualTo(2);
    }

    @Test
    void sweepPreservesWinningPaidReservationAndRecoversOnlyDifferentCandidate() {
        var losing = arrange(OrderStatus.PENDING_PAYMENT);
        long winnerReservation = originalReservation(losing);
        long otherReservation = IDS.incrementAndGet();
        assertThat(processor.prepareConfirmation(verified(losing), otherReservation, losing.eventId())).isTrue();
        long claim = workLedger.findByReservationId(otherReservation).orElseThrow().claimId();
        makeDue(claim);
        sweepBatch();
        assertThat(workLedger.findByClaimId(claim).orElseThrow().origin().name()).isEqualTo("CONFIRMATION_ATTEMPT");
        verifyNoInteractions(stock, restorations);

        var winner = new PaymentApprovalCommand(UUID.randomUUID(), IDS.incrementAndGet(), losing.orderId(), losing.memberId(),
            losing.amount(), NOW, "CARD");
        assertThat(processor.prepareConfirmation(verified(winner), winnerReservation, winner.eventId())).isTrue();
        processor.complete(winner, verified(winner), StockConfirmation.confirmed(winnerReservation));
        assertThat(workLedger.findByReservationId(winnerReservation)).isEmpty();

        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(otherReservation, losing.orderId());
        makeDue(claim);
        sweepBatch();
        makeDue(claim);
        sweepBatch();
        assertThat(workLedger.findByClaimId(claim).orElseThrow().status().name()).isEqualTo("RESTORED");
        verify(stock, never()).release(winnerReservation, losing.orderId());
        verify(restorations).restoreCancellation(eq(claim), eq(otherReservation), any());
        assertThat(payments.findPaidByOrderId(losing.orderId()).orElseThrow().stockReservationId()).isEqualTo(winnerReservation);
        assertThat(payments.findByPaymentId(losing.paymentId())).isEmpty();
        verifyNoInteractions(remotePayment);
    }

    @Test
    void candidateInsertCommitFailurePreventsConfirmAndAbandonmentCommitFailurePreventsProductCall() {
        var command = arrange(OrderStatus.PENDING_PAYMENT);
        long reservation = originalReservation(command);
        try {
            installFailure(command, true, false);
            assertThat(sqlState(org.assertj.core.api.Assertions.catchThrowable(() -> facade.approve(command)))).isEqualTo("P0001");
            assertThat(workLedger.findByReservationId(reservation)).isEmpty();
            verifyNoInteractions(stock, restorations);
        } finally {
            removeFailure(command, true);
        }
        assertThat(processor.prepareConfirmation(verified(command), reservation, command.eventId())).isTrue();
        processor.complete(command, verified(command), StockConfirmation.stockUnavailable());
        long claim = workLedger.findByReservationId(reservation).orElseThrow().claimId();
        try {
            installSweepCommitFailure(command, "new.origin='ABANDONED_CONFIRMATION'");
            makeDue(claim);
            sweepBatch();
            assertThat(workLedger.findByClaimId(claim).orElseThrow().origin().name()).isEqualTo("CONFIRMATION_ATTEMPT");
            verifyNoInteractions(stock, restorations);
        } finally {
            removeFailure(command, true);
        }
        makeDue(claim);
        sweepBatch();
        assertThat(workLedger.findByClaimId(claim).orElseThrow().origin().name()).isEqualTo("ABANDONED_CONFIRMATION");
        makeDue(claim);
        sweepBatch();
        verify(stock).release(reservation, command.orderId());
        verifyNoInteractions(restorations);
        assertThat(workLedger.findByClaimId(claim)).isEmpty();
    }

    @Test
    void abandonedRestoreCompletionCommitFailureRetriesIdenticalClaimWithoutReplyOrInbox() {
        var command = arrange(OrderStatus.PENDING_PAYMENT);
        long reservation = originalReservation(command);
        assertThat(processor.prepareConfirmation(verified(command), reservation, command.eventId())).isTrue();
        processor.complete(command, verified(command), StockConfirmation.stockUnavailable());
        long claim = workLedger.findByReservationId(reservation).orElseThrow().claimId();
        makeDue(claim);
        sweepBatch();
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, command.orderId());
        var order = orders.findById(command.orderId()).orElseThrow();
        try {
            installSweepCommitFailure(command, "new.status='RESTORED'");
            makeDue(claim);
            sweepBatch();
            var pending = workLedger.findByClaimId(claim).orElseThrow();
            assertThat(pending.status().name()).isEqualTo("RESTORE_PENDING");
            assertThat(sqlState(org.assertj.core.api.Assertions.catchThrowable(() -> sweepProcessor.completeConfirmation(pending, true))))
                .isEqualTo("P0001");
        } finally {
            removeFailure(command, true);
        }
        makeDue(claim);
        sweepBatch();
        assertThat(workLedger.findByClaimId(claim).orElseThrow().status().name()).isEqualTo("RESTORED");
        verify(restorations, times(2)).restoreCancellation(eq(claim), eq(reservation), any());
        verifyNoInteractions(remotePayment);
        assertThat(orders.findById(command.orderId()).orElseThrow()).isEqualTo(order);
        assertThat(jdbc.queryForObject("select count(*) from orders.processed_event where event_id=?", Long.class, command.eventId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from orders.outbox where aggregate_id=?", Long.class, Long.toString(command.orderId())))
            .isEqualTo(1);
    }

    @Test
    void unavailableProbeWithSweepRejectsOnceAndSweepRestoresLeftoverConfirmationWithSameClaim() {
        var command = arrange(OrderStatus.PENDING_PAYMENT);
        long reservation = originalReservation(command);
        // 확정 시도 행 커밋 → 원격 확정 성공 → 결제 기록 전 중단, 그 뒤 주문이 취소된 상태를 만든다.
        assertThat(processor.prepareConfirmation(verified(command), reservation, command.eventId())).isTrue();
        long claim = workLedger.findByReservationId(reservation).orElseThrow().claimId();
        jdbc.update("update orders.orders set status='CANCELED',version=version+1 where id=?", command.orderId());
        // 스윕이 켜진 Facade 가 프로브 503 뒤에 하는 일 — 확정 없음으로 반영한다(분기 자체는 OrderPaymentEventFacadeTest).
        assertThat(processor.complete(command, verified(command), null)).isEmpty();
        facade.approve(command); // 재전달은 inbox 로 끝난다

        OrderPayment rejected = payments.findByPaymentId(command.paymentId()).orElseThrow();
        assertThat(rejected.result()).isEqualTo(OrderPayment.Result.REJECTED_ORDER_CANCELED);
        assertThat(rejected.restorationClaimId()).isNull();
        assertThat(rejectedReplies(command)).isEqualTo(1);
        var waiting = workLedger.findByClaimId(claim).orElseThrow();
        assertThat(waiting.origin().name()).isEqualTo("CONFIRMATION_ATTEMPT");
        assertThat(waiting.status().name()).isEqualTo("RESTORE_PENDING");
        verifyNoInteractions(stock, restorations);

        // product 회복 — 스윕이 버려진 확정으로 바꾼 뒤 같은 클레임으로 복원한다. 회신은 더 나가지 않는다.
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, command.orderId());
        makeDue(claim);
        sweepBatch();
        assertThat(workLedger.findByClaimId(claim).orElseThrow().origin().name()).isEqualTo("ABANDONED_CONFIRMATION");
        makeDue(claim);
        sweepBatch();

        var restored = workLedger.findByClaimId(claim).orElseThrow();
        assertThat(restored.status().name()).isEqualTo("RESTORED");
        verify(restorations, times(1)).restoreCancellation(claim, reservation, new TreeMap<>(Map.of(101L, 1)));
        assertThat(rejectedReplies(command)).isEqualTo(1);
        assertThat(payments.findByPaymentId(command.paymentId()).orElseThrow().restoredAt()).isNull();
    }

    @Test
    void unavailableProbeWithoutSweepLeavesNoRecordForRedelivery() {
        var command = arrange(OrderStatus.CANCELED);
        long reservation = originalReservation(command);
        doThrow(new StockReservationException(StockReservationException.Failure.UNKNOWN)).when(stock).release(reservation, command.orderId());

        assertThatThrownBy(() -> facade.approve(command)).isInstanceOf(RuntimeException.class);

        assertThat(payments.findByPaymentId(command.paymentId())).isEmpty();
        assertThat(rejectedReplies(command)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from orders.processed_event where event_id=?", Long.class, command.eventId())).isZero();
    }

    private long rejectedReplies(PaymentApprovalCommand command) {
        return jdbc.queryForObject("select count(*) from orders.outbox where aggregate_id=? and event_type='order-payment-rejected'", Long.class,
            Long.toString(command.orderId()));
    }

    private long originalReservation(PaymentApprovalCommand command) {
        return jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
    }

    private void makeDue(long claim) {
        jdbc.update("update orders.order_stock_restoration set next_attempt_at=? where claim_id=?", java.sql.Timestamp.from(NOW), claim);
    }

    private static VerifiedPayment verified(PaymentApprovalCommand command) {
        return new VerifiedPayment(command.paymentId(), command.orderId(), command.memberId(), command.amount(), NOW, "DONE");
    }

    @Test
    void sweepClaimCommitFailureSkipsRemoteAndContinuesOtherRows() {
        var rejected = arrange(OrderStatus.CANCELED);
        var unclaimed = sweepIntent(rejected);
        var next = arrange(OrderStatus.CANCELED);
        sweepIntent(next);
        try {
            installSweepCommitFailure(rejected, "new.attempts > old.attempts and new.status='RESTORE_PENDING'");
            var due = workLedger.findByClaimId(unclaimed.restorationClaimId()).orElseThrow();
            var claim = due.claimAttempt(NOW, Duration.ofMinutes(1), Duration.ofHours(1));
            var failure = org.assertj.core.api.Assertions.catchThrowable(() -> sweepProcessor.claim(due, claim, NOW));
            assertThat(sqlState(failure)).isEqualTo("P0001");
            sweepBatch();

            assertThat(freshJdbc().queryForObject("select attempts from orders.order_stock_restoration where claim_id=?",
                Integer.class, unclaimed.restorationClaimId())).isZero();
            assertWork(payments.findByPaymentId(rejected.paymentId()).orElseThrow(), "RESTORE_PENDING");
            verify(remotePayment, never()).findPayment(rejected.paymentId());
            assertSweepResult(next, "RESTORED", 1, false);
            verify(restorations, times(1)).restoreCancellation(anyLong(), anyLong(), any());
        } finally {
            removeFailure(rejected, true);
            jdbc.update("update orders.order_stock_restoration set next_attempt_at=? where claim_id=?",
                java.sql.Timestamp.from(NOW.plusSeconds(7200)), unclaimed.restorationClaimId());
        }
    }

    @Test
    void sweepCompletionCommitFailureRollsBackBothLedgersAndReplyThenReusesClaim() {
        var command = arrange(OrderStatus.CANCELED);
        var pending = sweepIntent(command);
        try {
            installSweepCommitFailure(command, "new.status='RESTORED'");
            sweepBatch();
            var claim = workLedger.findByClaimId(pending.restorationClaimId()).orElseThrow();
            var failure = org.assertj.core.api.Assertions.catchThrowable(() -> sweepProcessor.complete(claim, false));
            assertThat(sqlState(failure)).isEqualTo("P0001");

            assertThat(freshJdbc().queryForObject("select attempts from orders.order_stock_restoration where claim_id=?",
                Integer.class, pending.restorationClaimId())).isEqualTo(1);
            assertSweepResult(command, "RESTORE_PENDING", 0, false);
            assertThat(freshJdbc().queryForObject("select restored_at from orders.order_payment where payment_id=?",
                Object.class, command.paymentId())).isNull();
            verify(restorations).restoreCancellation(eq(pending.restorationClaimId()), eq(pending.stockReservationId()), any());
        } finally {
            removeFailure(command, true);
        }
        expireSweepLease(pending);
        sweepBatch();
        assertSweepResult(command, "RESTORED", 1, false);
        verify(restorations, times(2)).restoreCancellation(eq(pending.restorationClaimId()), eq(pending.stockReservationId()), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sweepLateFailureDoesNotOverwriteNewLeaseAndLateSuccessCanFinishHeld(boolean firstFails) throws Exception {
        var command = arrange(OrderStatus.CANCELED);
        var pending = sweepIntent(command);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == 1) {
                entered.countDown();
                awaitLatch(release);
                if (!firstFails) { return null; }
            } else if (firstFails) {
                throw new StockReservationException(StockReservationException.Failure.UNKNOWN);
            }
            throw new StockReservationException(StockReservationException.Failure.NOT_CONFIRMED);
        }).when(restorations).restoreCancellation(eq(pending.restorationClaimId()), eq(pending.stockReservationId()), any());

        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(this::sweepBatch);
            try {
                awaitLatch(entered);
                sweepBatch();
                assertThat(calls).hasValue(1);
                expireSweepLease(pending);
                sweepBatch();
                assertThat(calls).hasValue(2);
                assertSweepResult(command, firstFails ? "RESTORE_PENDING" : "HELD", 0, false);
            } finally {
                release.countDown();
            }
            first.get(20, TimeUnit.SECONDS);
        }
        assertSweepResult(command, firstFails ? "RESTORE_PENDING" : "RESTORED", firstFails ? 0 : 1, false);
        assertThat(workLedger.findByClaimId(pending.restorationClaimId()).orElseThrow().attempts()).isEqualTo(2);
    }

    @Test
    void sweepAndInlineCompeteForCompletionInIndependentTransactions() throws Exception {
        var command = arrange(OrderStatus.CANCELED);
        var pending = sweepIntent(command);
        var payment = new VerifiedPayment(command.paymentId(), command.orderId(), command.memberId(), command.amount(), NOW, "DONE");
        CountDownLatch sweepAtCas = new CountDownLatch(1);
        CountDownLatch inlineAtCas = new CountDownLatch(1);
        var writes = (OrderPaymentRepositoryAdapter) AopTestUtils.getUltimateTargetObject(paymentWrites);
        AtomicInteger writers = new AtomicInteger();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            if (writers.incrementAndGet() == 1) {
                sweepAtCas.countDown();
                awaitLatch(inlineAtCas);
            } else {
                inlineAtCas.countDown();
            }
            return invocation.callRealMethod();
        }).when(writes).markRestored(eq(pending.id()), any());
        try (var executor = Executors.newSingleThreadExecutor()) {
            var sweeping = executor.submit(this::sweepBatch);
            try {
                awaitLatch(sweepAtCas);
                processor.completeRestoration(command.eventId(), pending, payment);
            } finally {
                inlineAtCas.countDown();
            }
            sweeping.get(20, TimeUnit.SECONDS);
        }
        assertThat(writers).hasValue(2);
        assertSweepResult(command, "RESTORED", 1, true);
    }

    @Test
    void kafkaExhaustionReachesDltThenScheduledSweepRecoversWithoutRedelivery() throws Exception {
        var command = arrange(OrderStatus.CANCELED);
        long reservation = jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
        doThrow(new StockReservationException(StockReservationException.Failure.CONFIRMED)).when(stock).release(reservation, command.orderId());
        AtomicBoolean productAvailable = new AtomicBoolean();
        var appliedClaims = java.util.concurrent.ConcurrentHashMap.<Long>newKeySet();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (!productAvailable.get()) {
                throw new StockReservationException(StockReservationException.Failure.UNKNOWN);
            }
            appliedClaims.add(invocation.getArgument(0));
            return null;
        }).when(restorations).restoreCancellation(anyLong(), anyLong(), any());

        String topic = "commerce-foundry.test.payment.sweep-" + UUID.randomUUID();
        String dlt = TopicNames.deadLetterTopic(topic);
        String group = "sweep-source-" + UUID.randomUUID();
        var codec = new EventEnvelopeCodec(65536);
        var producer = new DefaultKafkaProducerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers()),
            new StringSerializer(), new StringSerializer());
        var kafka = new KafkaTemplate<>(producer);
        var consumers = new DefaultKafkaConsumerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers(),
            "group.id", group, "auto.offset.reset", "earliest", "enable.auto.commit", false, "max.poll.records", 1),
            new StringDeserializer(), new StringDeserializer());
        AtomicInteger failures = new AtomicInteger();
        AtomicInteger accepted = new AtomicInteger();
        try (var admin = AdminClient.create(Map.of("bootstrap.servers", bootstrapServers()));
            var deadLetters = new KafkaConsumer<String, String>(Map.of("bootstrap.servers", bootstrapServers(), "enable.auto.commit", false),
                new StringDeserializer(), new StringDeserializer())) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1), new NewTopic(dlt, 1, (short) 1))).all().get(10, TimeUnit.SECONDS);
            var partition = new TopicPartition(dlt, 0);
            deadLetters.assign(List.of(partition));
            deadLetters.seekToBeginning(List.of(partition));
            var consumer = startConsumer(topic, consumers, kafka, accepted, failure -> failures.incrementAndGet(),
                new MessagingProperties.Retry(8, Duration.ofMillis(50), 2, Duration.ofMillis(100)));
            try {
                send(kafka, topic, codec, command);
                var records = await().pollInSameThread().atMost(Duration.ofSeconds(40))
                    .until(() -> deadLetters.poll(Duration.ofMillis(100)), batch -> !batch.isEmpty());
                assertThat(records.count()).isEqualTo(1);
                var record = records.iterator().next();
                assertThat(record.key()).isEqualTo(Long.toString(command.orderId()));
                assertThat(codec.decode(record.value()).eventId()).isEqualTo(command.eventId());
                assertThat(new String(record.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_TOPIC).value(), StandardCharsets.UTF_8)).isEqualTo(topic);
                assertThat(ByteBuffer.wrap(record.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION).value()).getInt()).isZero();
                assertThat(ByteBuffer.wrap(record.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_OFFSET).value()).getLong()).isZero();
                awaitCommittedOffset(admin, group, topic, 1L);
                assertThat(failures).hasValue(8);
                assertThat(accepted).hasValue(0);
                assertSweepResult(command, "RESTORE_PENDING", 0, false);
            } finally {
                consumer.stop();
            }
            assertThat(consumer.isRunning()).isFalse();

            var pending = payments.findByPaymentId(command.paymentId()).orElseThrow();
            assertThat(pending.awaitsRestoration()).isTrue();
            productAvailable.set(true);
            expireSweepLease(pending);
            AtomicInteger ticks = new AtomicInteger();
            schedulerContext((batch, initial, maximum) -> {
                sweep.sweep(batch, initial, maximum);
                ticks.incrementAndGet();
            }).withUserConfiguration(SchedulingFixture.class).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(OrderPaymentRestorationSweepScheduler.class);
                await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(ticks.get()).isGreaterThanOrEqualTo(2));
                assertSweepResult(command, "RESTORED", 1, false);
            });

            assertThat(failures).hasValue(8);
            assertThat(accepted).hasValue(0);
            awaitCommittedOffset(admin, group, topic, 1L);
            assertThat(deadLetters.poll(Duration.ofMillis(200)).count()).isZero();
            assertThat(appliedClaims).containsExactly(pending.restorationClaimId());
            verify(restorations, times(9)).restoreCancellation(pending.restorationClaimId(), reservation,
                new TreeMap<>(Map.of(101L, 1)));
            String payload = freshJdbc().queryForObject("select payload from orders.outbox where aggregate_id=? and event_type='order-payment-rejected'",
                String.class, Long.toString(command.orderId()));
            assertThat(codec.decode(payload).payload().get("reason").asString()).isEqualTo("ORDER_CANCELED");
        } finally {
            producer.destroy();
        }
    }

    @Test
    void lateShedLockUnlockLetsThirdTickEnterWithoutRepeatingTheRestoration() {
        var command = arrange(OrderStatus.CANCELED);
        var pending = sweepIntent(command);
        CountDownLatch firstStock = new CountDownLatch(1);
        CountDownLatch secondStock = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        CountDownLatch finishSecond = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var appliedClaims = java.util.concurrent.ConcurrentHashMap.<Long>newKeySet();
        doAnswer(invocation -> {
            boolean first = calls.getAndIncrement() == 0;
            (first ? firstStock : secondStock).countDown();
            awaitLatch(first ? finishFirst : finishSecond);
            if (first) {
                throw new StockReservationException(StockReservationException.Failure.NOT_CONFIRMED);
            }
            appliedClaims.add(invocation.getArgument(0));
            return null;
        }).when(restorations).restoreCancellation(eq(pending.restorationClaimId()), eq(pending.stockReservationId()), any());

        var runner = schedulerContext(sweep);
        runner.run(first -> runner.run(second -> runner.run(third -> {
            assertThat(first).hasNotFailed();
            assertThat(second).hasNotFailed();
            assertThat(third).hasNotFailed();
            try (var executor = Executors.newFixedThreadPool(2)) {
                var beforeExpiry = executor.submit(first.getBean(OrderPaymentRestorationSweepScheduler.class)::sweepDuePaymentRestorations);
                try {
                    awaitLatch(firstStock);
                    assertThat(second.getBean(OrderPaymentRestorationLock.class).runIfAcquired(Duration.ofMinutes(5), () -> {
                        throw new AssertionError("the first scheduler still owns the lock");
                    })).isFalse();
                    assertThat(calls).hasValue(1);
                    jdbc.update("update orders.shedlock set lock_until=clock_timestamp()-interval '1 second' where name='order-payment-restoration'");
                    expireSweepLease(pending);
                    var afterExpiry = executor.submit(second.getBean(OrderPaymentRestorationSweepScheduler.class)::sweepDuePaymentRestorations);
                    awaitLatch(secondStock);
                    finishFirst.countDown();
                    beforeExpiry.get(20, TimeUnit.SECONDS);
                    assertSweepResult(command, "RESTORE_PENDING", 0, false);
                    var active = workLedger.findByClaimId(pending.restorationClaimId()).orElseThrow();
                    assertThat(active.attempts()).isEqualTo(2);
                    assertThat(active.nextAttemptAt()).isAfter(NOW);
                    assertThat(third.getBean(OrderPaymentRestorationLock.class).runIfAcquired(Duration.ofMinutes(5), this::sweepBatch)).isTrue();
                    assertThat(calls).hasValue(2);
                    assertThat(workLedger.findByClaimId(pending.restorationClaimId())).contains(active);
                    finishSecond.countDown();
                    afterExpiry.get(20, TimeUnit.SECONDS);
                } finally {
                    finishFirst.countDown();
                    finishSecond.countDown();
                }
            }
        })));
        assertThat(appliedClaims).containsExactly(pending.restorationClaimId());
        assertSweepResult(command, "RESTORED", 1, false);
    }

    private ApplicationContextRunner schedulerContext(PaymentRestorationSweepUseCase useCase) {
        return new ApplicationContextRunner().withUserConfiguration(OrderPaymentRestorationLockConfig.class)
            .withPropertyValues("order.payment-restoration.sweep.enabled=true", "order.payment-restoration.sweep.interval=1s",
                "spring.cloud.openfeign.client.config.default.connect-timeout=2000",
                "spring.cloud.openfeign.client.config.default.read-timeout=3000")
            .withBean(DataSource.class, () -> new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()))
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(PaymentRestorationSweepUseCase.class, () -> useCase);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingFixture {
    }

    private void assertSweepResult(PaymentApprovalCommand command, String status, long replies, boolean inline) {
        JdbcTemplate fresh = freshJdbc();
        assertWork(payments.findByPaymentId(command.paymentId()).orElseThrow(), status);
        assertThat(fresh.queryForObject("select count(*) from orders.outbox where aggregate_id=?",
            Long.class, Long.toString(command.orderId()))).isEqualTo(replies);
        assertThat(fresh.queryForObject("select count(*) from orders.processed_event where event_id=?",
            Long.class, command.eventId())).isEqualTo(inline ? 1 : 0);
    }

    private void installSweepCommitFailure(PaymentApprovalCommand command, String condition) {
        String name = "test_b1_fail_" + command.paymentId();
        jdbc.execute("create function orders." + name + "() returns trigger language plpgsql as $$ begin "
            + "raise exception using errcode='P0001', message='sweep test deferred commit failure'; end $$");
        jdbc.execute("create constraint trigger " + name + " after update on orders.order_stock_restoration "
            + "deferrable initially deferred for each row when (new.payment_id=" + command.paymentId() + " and " + condition
            + ") execute function orders." + name + "()");
    }

    private void installFailure(PaymentApprovalCommand command, boolean deferred, boolean completion) {
        String name = "test_b1_fail_" + command.paymentId();
        String condition = "payment_id=" + command.paymentId() + (completion ? " and status='RESTORED'" : "");
        if (!deferred) {
            jdbc.execute("alter table orders.order_stock_restoration add constraint " + name + " check (not (" + condition + "))");
            return;
        }
        // 시험 대상 결제 행만 flush 이후 실제 connection commit에서 거절한다.
        jdbc.execute("create function orders." + name + "() returns trigger language plpgsql as $$ begin "
            + "raise exception using errcode='P0001', message='B1 test deferred commit failure'; end $$");
        jdbc.execute("create constraint trigger " + name + " after " + (completion ? "update" : "insert")
            + " on orders.order_stock_restoration deferrable initially deferred for each row when (new.payment_id=" + command.paymentId()
            + (completion ? " and new.status='RESTORED'" : "") + ") execute function orders." + name + "()");
    }

    private void removeFailure(PaymentApprovalCommand command, boolean deferred) {
        String name = "test_b1_fail_" + command.paymentId();
        if (deferred) {
            jdbc.execute("drop trigger if exists " + name + " on orders.order_stock_restoration");
            jdbc.execute("drop function if exists orders." + name + "()");
        } else {
            jdbc.execute("alter table orders.order_stock_restoration drop constraint if exists " + name);
        }
    }

    private static String sqlState(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql) { return sql.getSQLState(); }
        }
        return null;
    }

    private static JdbcTemplate freshJdbc() {
        return new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @Test
    void kafkaRedeliversAfterActualNowaitExhaustionAndCommitsPaidExactlyOnce() throws Exception {
        var command = arrange(OrderStatus.PENDING_PAYMENT);
        long reservation = originalReservation(command);
        CountDownLatch confirmEntered = new CountDownLatch(1);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        CountDownLatch exhausted = new CountDownLatch(1);
        CountDownLatch committed = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        AtomicInteger deliveries = new AtomicInteger();
        when(stock.confirm(reservation)).thenAnswer(invocation -> {
            confirmEntered.countDown();
            awaitLatch(holding);
            return new StockConfirmationQueryResult(reservation, command.orderId());
        });
        String topic = "commerce-foundry.test.payment.nowait-" + UUID.randomUUID();
        var codec = new EventEnvelopeCodec(65536);
        var envelope = new EventEnvelope(command.eventId(), "payment-approved", 1, NOW, "payment", "payment", Long.toString(command.orderId()),
            codec.toTree(new PaymentApprovedEventListener.PaymentApprovedMessage(Long.toString(command.paymentId()), Long.toString(command.orderId()),
                Long.toString(command.memberId()), command.amount().amount(), command.amount().currency().name(), NOW, "CARD")));
        var producerFactory = new DefaultKafkaProducerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers()),
            new StringSerializer(), new StringSerializer());
        var kafka = new KafkaTemplate<>(producerFactory);
        var consumers = new DefaultKafkaConsumerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers(),
            "group.id", "commerce-foundry.test.order.payment-approved", "auto.offset.reset", "earliest", "enable.auto.commit", false, "max.poll.records", 1),
            new StringDeserializer(), new StringDeserializer());
        ConcurrentMessageListenerContainer<String, String> container = null;
        try (var executor = Executors.newSingleThreadExecutor(); var admin = AdminClient.create(Map.of("bootstrap.servers", bootstrapServers()))) {
            var lockHolder = executor.submit(() -> {
                awaitLatch(confirmEntered);
                new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                    orders.findByIdAndMemberIdForUpdate(command.orderId(), command.memberId()).orElseThrow();
                    holding.countDown();
                    awaitLatch(releaseLock);
                });
            });
            try {
                admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1), new NewTopic(topic + ".dlt", 1, (short) 1))).all().get(10, TimeUnit.SECONDS);
                container = startConsumer(topic, consumers, kafka, deliveries, failure -> {
                    assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessage("order payment conflict retry exhausted");
                    failures.incrementAndGet();
                    exhausted.countDown();
                    // ErrorHandler에 원래 예외를 다시 던지기 전에 부모 트랜잭션 커밋을 보장한다. 실제 재전달은 Kafka ErrorHandler가 한다.
                    awaitLatch(committed);
                });
                kafka.send(topic, envelope.aggregateId(), codec.encode(envelope)).get(10, TimeUnit.SECONDS);
                assertThat(exhausted.await(30, TimeUnit.SECONDS)).isTrue();
                assertThat(workLedger.findByReservationId(reservation).orElseThrow().origin().name()).isEqualTo("CONFIRMATION_ATTEMPT");
                assertThat(payments.findByPaymentId(command.paymentId())).isEmpty();
                assertThat(inbox.exists("commerce-foundry.test.order.payment-approved", command.eventId())).isFalse();
                assertThat(jdbc.queryForObject("select count(*) from orders.outbox where aggregate_id=?",
                    Long.class, Long.toString(command.orderId()))).isZero();
            } finally {
                confirmEntered.countDown();
                releaseLock.countDown();
                try {
                    lockHolder.get(20, TimeUnit.SECONDS);
                } finally {
                    committed.countDown();
                }
            }
            await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(deliveries).hasValue(1));
            assertThat(failures).hasValue(1);
            assertSingleReflection(command, codec);
        } finally {
            releaseLock.countDown();
            committed.countDown();
            if (container != null) {
                container.stop();
            }
            producerFactory.destroy();
        }
    }

    @Test
    void queuedApprovalsForPaidOrderPreserveWinningPaymentAndRejectLaterPaymentAfterRestart() throws Exception {
        PaymentApprovalCommand winner = arrange(OrderStatus.PENDING_PAYMENT);
        PaymentApprovalCommand newEnvelope = new PaymentApprovalCommand(UUID.randomUUID(), winner.paymentId(), winner.orderId(), winner.memberId(),
            winner.amount(), winner.approvedAt(), winner.method());
        PaymentApprovalCommand laterPayment = new PaymentApprovalCommand(UUID.randomUUID(), IDS.incrementAndGet(), winner.orderId(), winner.memberId(),
            winner.amount(), winner.approvedAt(), winner.method());
        when(remotePayment.findPayment(laterPayment.paymentId())).thenReturn(Optional.of(new PaymentQueryResult(laterPayment.paymentId(), laterPayment.orderId(),
            laterPayment.memberId(), "DONE", laterPayment.amount(), laterPayment.approvedAt(), laterPayment.method())));
        long reservation = originalReservation(winner);
        String orderKey = Long.toString(winner.orderId());
        String topic = "commerce-foundry.test.payment.payment-approved-same-order-" + UUID.randomUUID();
        String group = "commerce-foundry.test.order.payment-approved-same-order-" + UUID.randomUUID();
        var codec = new EventEnvelopeCodec(65536);
        var producerFactory = new DefaultKafkaProducerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers()),
            new StringSerializer(), new StringSerializer());
        var kafka = new KafkaTemplate<>(producerFactory);
        var consumers = new DefaultKafkaConsumerFactory<String, String>(Map.of("bootstrap.servers", bootstrapServers(), "group.id", group,
            "auto.offset.reset", "earliest", "enable.auto.commit", false, "max.poll.records", 1), new StringDeserializer(), new StringDeserializer());
        AtomicInteger deliveries = new AtomicInteger();
        ConcurrentMessageListenerContainer<String, String> container = null;
        try (var admin = AdminClient.create(Map.of("bootstrap.servers", bootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1), new NewTopic(topic + ".dlt", 1, (short) 1))).all().get(10, TimeUnit.SECONDS);
            container = startConsumer(topic, consumers, kafka, deliveries);
            send(kafka, topic, codec, winner);
            awaitCommittedOffset(admin, group, topic, 1);
            assertSingleReflection(winner, codec);
            OrderPayment originalPayment = payments.findByPaymentId(winner.paymentId()).orElseThrow();
            String originalReply = jdbc.queryForObject("select payload from orders.outbox where aggregate_id = ?", String.class, orderKey);
            container.stop();
            container = null;

            send(kafka, topic, codec, winner);
            send(kafka, topic, codec, laterPayment);
            send(kafka, topic, codec, newEnvelope);
            assertThat(payments.findByPaymentId(laterPayment.paymentId())).isEmpty();
            assertThat(deliveries).hasValue(1);

            container = startConsumer(topic, consumers, kafka, deliveries);
            awaitCommittedOffset(admin, group, topic, 4);

            assertThat(deliveries).hasValue(4);
            assertThat(payments.findPaidByOrderId(winner.orderId())).contains(originalPayment);
            OrderPayment rejected = payments.findByPaymentId(laterPayment.paymentId()).orElseThrow();
            assertThat(rejected.result()).isEqualTo(OrderPayment.Result.REJECTED_ALREADY_PAID);
            assertThat(rejected.stockReservationId()).isNull();
            assertThat(rejected.restorationClaimId()).isNull();
            assertThat(jdbc.queryForObject("select count(*) from orders.order_payment where order_id = ?", Long.class, winner.orderId())).isEqualTo(2);
            assertThat(jdbc.queryForObject("select status from orders.orders where id = ?", String.class, winner.orderId())).isEqualTo("PAID");
            assertThat(originalReservation(winner)).isEqualTo(reservation);
            assertThat(jdbc.queryForObject("select count(*) from orders.order_status_history where order_id = ? and to_status = 'PAID'",
                Long.class, winner.orderId())).isEqualTo(1);
            assertThat(jdbc.queryForList("select event_id from orders.processed_event where consumer_group = ? and event_id in (?, ?, ?)",
                UUID.class, "commerce-foundry.test.order.payment-approved", winner.eventId(), laterPayment.eventId(), newEnvelope.eventId()))
                .containsExactlyInAnyOrder(winner.eventId(), laterPayment.eventId(), newEnvelope.eventId());
            assertThat(jdbc.queryForList("select payload from orders.outbox where aggregate_id = ? order by id", String.class, orderKey))
                .satisfiesExactly(payload -> assertThat(payload).isEqualTo(originalReply), payload -> {
                    EventEnvelope reply = codec.decode(payload);
                    assertThat(reply.eventType()).isEqualTo("order-payment-rejected");
                    assertThat(reply.aggregateId()).isEqualTo(orderKey);
                    assertThat(reply.payload().path("orderId").asString()).isEqualTo(orderKey);
                    assertThat(reply.payload().path("paymentId").asString()).isEqualTo(Long.toString(laterPayment.paymentId()));
                    assertThat(reply.payload().path("reason").asString()).isEqualTo("ALREADY_PAID");
                });
            assertNoWork(winner.paymentId());
            assertNoWork(laterPayment.paymentId());
            verify(remotePayment, times(2)).findPayment(winner.paymentId());
            verify(remotePayment).findPayment(laterPayment.paymentId());
            verify(stock).confirm(reservation);
            verifyNoMoreInteractions(stock);
            verifyNoInteractions(restorations);
        } finally {
            if (container != null) {
                container.stop();
            }
            producerFactory.destroy();
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(45, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void parentNowaitSerializesPaidAndIntentDecisionsAcrossTwoTransactions(boolean paidFirst) throws Exception {
        var command = arrange(OrderStatus.PENDING_PAYMENT);
        long reservationId = jdbc.queryForObject("select stock_reservation_id from orders.orders where id=?", Long.class, command.orderId());
        var verified = new VerifiedPayment(command.paymentId(), command.orderId(), command.memberId(), command.amount(), NOW, "DONE");
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var winner = executor.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var before = orders.findByIdAndMemberIdForUpdate(command.orderId(), command.memberId()).orElseThrow();
                if (paidFirst) {
                    var paid = before.markPaid(reservationId);
                    orders.saveStatusChange(paid,
                        OrderStatusHistory.changedByService(IDS.incrementAndGet(), before, paid, OrderStatusHistory.PAYMENT_APPROVED));
                    payments.insert(OrderPayment.paid(IDS.incrementAndGet(), paid, IDS.incrementAndGet(), command.amount(), NOW, UUID.randomUUID()));
                } else {
                    // C2b 대비 영속 fixture: C1이 PENDING 주문에 의도를 만드는 실제 경로를 뜻하지 않는다.
                    payments.insert(OrderPayment.canceledAfterConfirmation(IDS.incrementAndGet(), command.orderId(), IDS.incrementAndGet(),
                        command.memberId(), command.amount(), NOW, reservationId, UUID.randomUUID(), IDS.incrementAndGet()));
                }
                holding.countDown();
                try {
                    assertThat(commit.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            }));
            try {
                assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> processor.complete(command, verified, StockConfirmation.confirmed(reservationId)))
                    .isInstanceOfAny(PessimisticLockingFailureException.class, jakarta.persistence.PessimisticLockException.class,
                        jakarta.persistence.LockTimeoutException.class);
                // 전체 승인 흐름은 이제 확정 요청 전에 영속 후보를 준비한다. 주문 잠금을 못 얻으면 이 단계에서 멈춘다.
                assertThatThrownBy(() -> facade.approve(command)).isInstanceOf(jakarta.persistence.QueryTimeoutException.class);
                verify(stock, never()).confirm(anyLong());
                assertThat(payments.findByPaymentId(command.paymentId())).isEmpty();
                assertThat(inbox.exists("commerce-foundry.test.order.payment-approved", command.eventId())).isFalse();
            } finally {
                commit.countDown();
            }
            winner.get(20, TimeUnit.SECONDS);
        }
        if (paidFirst) {
            jdbc.update("update orders.orders set status='CANCELED',version=version+1 where id=?", command.orderId());
        }

        // 승자의 커밋 뒤 실패한 동일 승인을 한 번 재전달한다. Kafka 자체 재전달이 아니라 명시적 재전달 모사다.
        facade.approve(command);

        var loser = payments.findByPaymentId(command.paymentId()).orElseThrow();
        assertThat(loser.result()).isEqualTo(paidFirst ? OrderPayment.Result.REJECTED_ORDER_CANCELED : OrderPayment.Result.REJECTED_STOCK_UNAVAILABLE);
        assertThat(loser.restorationClaimId()).isNull();
        assertNoWork(command.paymentId());
        assertThat(payments.findPaidByOrderId(command.orderId()).isPresent()).isEqualTo(paidFirst);
        assertThat(payments.existsRestorationIntent(command.orderId(), reservationId)).isEqualTo(!paidFirst);
        assertThat(inbox.exists("commerce-foundry.test.order.payment-approved", command.eventId())).isTrue();
        assertThat(jdbc.queryForObject("select count(*) from orders.order_payment where payment_id=?", Long.class, command.paymentId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from orders.outbox where aggregate_id=? and event_type='order-payment-rejected'",
            Long.class, Long.toString(command.orderId()))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from orders.order_status_history where order_id=? and to_status='PAID'",
            Long.class, command.orderId())).isEqualTo(paidFirst ? 1 : 0);
    }
    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Container static final KafkaContainer KAFKA = MessagingKafkaContainers.kafka();

    @Override protected String bootstrapServers() { return KAFKA.getBootstrapServers(); }
}
