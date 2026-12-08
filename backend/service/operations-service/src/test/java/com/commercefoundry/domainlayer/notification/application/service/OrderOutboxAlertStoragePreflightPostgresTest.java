package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.NotificationEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.OutboxAlertStateEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.NotificationRepository;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.OutboxAlertStateRepository;
import com.commercefoundry.domainlayer.notification.application.info.PaymentOutboxObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRepositoryPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.PaymentOutboxAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentOutboxAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "operations.jobs.worker.enabled=false",
    "operations.jobs.planner.enabled=false", "commerce.messaging.enabled=false"})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OrderOutboxAlertStoragePreflightPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    private static final Instant START = Instant.parse("2026-12-08T02:00:00Z");
    private static final Instant EARLIEST = START.minusSeconds(300);
    private static final String PAYMENT = OutboxAlertStatePort.PAYMENT;
    private static final String PAYMENT_ALERT = "PAYMENT_OUTBOX_ALERT";
    // Candidate keys for this isolated experiment. Production has no order state key or delivery route.
    private static final String ORDER_CANDIDATE = "ORDER";
    private static final String ORDER_ALERT_CANDIDATE = "ORDER_OUTBOX_ALERT";

    @Autowired private OutboxAlertStatePort statePort;
    @Autowired private OutboxAlertStateRepository states;
    @Autowired private NotificationRepository notifications;
    @Autowired private NotificationRepositoryPort notificationPort;
    @Autowired private PaymentOutboxAlertStateProcessor paymentProcessor;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoBean private PaymentOutboxAlertPushPort paymentPush;
    @MockitoBean private Clock clock;
    @MockitoBean(name = "paymentOutboxAlertTicker") private LongSupplier paymentTicker;

    private final List<Long> visibleAfterCommit = new ArrayList<>();

    @BeforeEach
    void seedPaymentIncidentThroughTheProductionProcessor() {
        when(clock.instant()).thenReturn(START);
        when(paymentTicker.getAsLong()).thenReturn(0L);
        notifications.deleteAll();
        states.deleteAll();

        paymentProcessor.accept(new PaymentOutboxObservationInfo(START, 1, EARLIEST), List.of(7L), START, START, 0);
        assertThat(paymentState().status()).isEqualTo(OutboxAlertState.Status.ACTIVE);
        assertThat(notifications.findAll()).singleElement().satisfies(row -> {
            assertThat(row.getSourceType()).isEqualTo(PAYMENT_ALERT);
            assertThat(row.getSeverity()).isEqualTo(NotificationSeverity.CRITICAL);
        });
    }

    @Test
    void existingAllowlistAndCheckRejectAnOrderStateAndRollBackItsNotification() {
        var payment = paymentState();
        assertThatThrownBy(() -> statePort.findLocked(ORDER_CANDIDATE)).isInstanceOf(IllegalArgumentException.class);

        assertConstraint("23514", "ck_outbox_alert_state_source", () -> transaction().executeWithoutResult(status -> {
            var notice = new Notice(11L, 31L, 7L);
            registerCommitProbe(List.of(notice));
            insert(notice, NotificationSeverity.CRITICAL);
            states.saveAndFlush(new OutboxAlertStateEntity(ORDER_CANDIDATE, payment));
        }));

        assertThat(states.findById(ORDER_CANDIDATE)).isEmpty();
        assertThat(orderAlerts()).isEmpty();
        assertThat(visibleAfterCommit).isEmpty();
        assertThat(paymentState()).isEqualTo(payment);
        verify(paymentPush).enqueue(anyList());
    }

    @Test
    void isolatedCheckCandidateSupportsSeparateWatermarksAndCommittedRetry() {
        // Only this disposable PostgreSQL instance uses the proposed CHECK. The mapped adapter still rejects ORDER.
        replaceSourceCheck(true);
        try {
            var payment = paymentState();
            long paymentVersion = states.findById(PAYMENT).orElseThrow().getVersion();
            long paymentSourceId = notifications.findAll().getFirst().getSourceId();
            var opening = new Notice(11L, paymentSourceId, 7L);
            assertThat(recordCandidate(START, START, 1, EARLIEST, List.of(opening))).isEqualTo(OutboxAlertState.Signal.STALLED);
            assertThat(visibleAfterCommit).containsExactly(11L);
            assertThat(notifications.findAll()).extracting(NotificationEntity::getSourceId).containsExactly(paymentSourceId, paymentSourceId);

            var active = states.findById(ORDER_CANDIDATE).orElseThrow();
            long openVersion = active.getVersion();
            Instant now = START.plusSeconds(90);
            for (Instant replayed : List.of(START.minusSeconds(1), START)) {
                assertThat(recordCandidate(replayed, START.plusSeconds(1), 0, null, List.of())).isEqualTo(OutboxAlertState.Signal.NONE);
            }
            // The timestamp is newer than the source watermark but is too old at the final decision.
            assertThat(recordCandidate(START.plusSeconds(1), now, 0, null, List.of())).isEqualTo(OutboxAlertState.Signal.NONE);
            assertThat(states.findById(ORDER_CANDIDATE).orElseThrow().getVersion()).isEqualTo(openVersion);
            assertThat(orderAlerts()).hasSize(1);

            var recovery = List.of(new Notice(12L, 32L, 7L), new Notice(13L, 33L, 8L));
            // Force a real failure on the second recipient after state and first recipient have been flushed.
            var conflict = new Notice(14L, 33L, 9L);
            insert(conflict, NotificationSeverity.CRITICAL);
            assertConstraint("23505", "uk_notification_source_type_source_id_kind", () -> recordCandidate(now, now, 0, null, recovery));
            assertThat(states.findById(ORDER_CANDIDATE).orElseThrow().getVersion()).isEqualTo(openVersion);
            assertThat(orderAlerts()).extracting(NotificationEntity::getId).containsExactlyInAnyOrder(11L, 14L);
            assertThat(visibleAfterCommit).containsExactly(11L);

            notifications.deleteById(conflict.id());
            assertThat(recordCandidate(now, now, 0, null, recovery)).isEqualTo(OutboxAlertState.Signal.RECOVERED);
            assertThat(recordCandidate(now, now, 0, null, List.of())).isEqualTo(OutboxAlertState.Signal.NONE);
            assertThat(recordCandidate(now.plusSeconds(1), now.plusSeconds(1), 0, null, List.of()))
                .isEqualTo(OutboxAlertState.Signal.NONE);
            assertThat(states.findById(ORDER_CANDIDATE).orElseThrow().toDomain().status()).isEqualTo(OutboxAlertState.Status.NORMAL);
            assertThat(orderAlerts()).filteredOn(row -> row.getSeverity() == NotificationSeverity.INFO)
                .extracting(NotificationEntity::getRecipientMemberId).containsExactlyInAnyOrder(7L, 8L);
            assertThat(visibleAfterCommit).containsExactly(11L, 12L, 13L);
            assertThat(paymentState()).isEqualTo(payment);
            assertThat(states.findById(PAYMENT).orElseThrow().getVersion()).isEqualTo(paymentVersion);
            assertThat(notifications.findAll()).filteredOn(row -> PAYMENT_ALERT.equals(row.getSourceType())).hasSize(1);

            when(clock.instant()).thenReturn(now);
            var paymentRecovery = new PaymentOutboxObservationInfo(now, 0, null);
            paymentProcessor.accept(paymentRecovery, List.of(7L), now, now, 0);
            paymentProcessor.accept(paymentRecovery, List.of(7L), now, now, 0);
            assertThat(paymentState().status()).isEqualTo(OutboxAlertState.Status.NORMAL);
            assertThat(orderAlerts()).hasSize(3);
            verify(paymentPush, times(2)).enqueue(anyList());
        } finally {
            states.deleteById(ORDER_CANDIDATE);
            replaceSourceCheck(false);
        }
    }

    private OutboxAlertState.Signal recordCandidate(Instant observed, Instant now, long count, Instant oldest, List<Notice> notices) {
        return transaction().execute(status -> {
            // A test fixture exercises the existing domain decision and repositories. It is not a production collector.
            var stored = states.findLocked(ORDER_CANDIDATE).orElse(null);
            var previous = stored == null ? null : stored.toDomain();
            var decision = OutboxAlertState.accept(previous, observed, count, oldest, now,
                Duration.ofMinutes(5), Duration.ofHours(1), Duration.ofSeconds(30));
            if (decision.state() != previous) {
                if (stored == null) {
                    states.saveAndFlush(new OutboxAlertStateEntity(ORDER_CANDIDATE, decision.state()));
                } else {
                    stored.accept(decision.state());
                    states.flush();
                }
            }
            assertThat(notices.isEmpty()).isEqualTo(decision.signal() == OutboxAlertState.Signal.NONE);
            if (!notices.isEmpty()) {
                var severity = decision.signal() == OutboxAlertState.Signal.STALLED ? NotificationSeverity.CRITICAL : NotificationSeverity.INFO;
                registerCommitProbe(notices);
                for (var notice : notices) {
                    insert(notice, severity);
                }
                committedRead().executeWithoutResult(read -> notices.forEach(notice -> assertThat(notifications.existsById(notice.id())).isFalse()));
            }
            return decision.signal();
        });
    }

    private void registerCommitProbe(List<Notice> notices) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                committedRead().executeWithoutResult(read ->
                    notices.forEach(notice -> assertThat(notifications.existsById(notice.id())).isTrue()));
                notices.forEach(notice -> visibleAfterCommit.add(notice.id()));
            }
        });
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    private TransactionTemplate committedRead() {
        var read = transaction();
        read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        read.setReadOnly(true);
        return read;
    }

    private void insert(Notice notice, NotificationSeverity severity) {
        notificationPort.insert(Notification.create(notice.id(), new NotificationRequest(NotificationKind.ANOMALY, severity,
            "합성 검증 알림", null, notice.recipientId(), ORDER_ALERT_CANDIDATE, notice.sourceId())));
    }

    private OutboxAlertState paymentState() {
        return states.findById(PAYMENT).orElseThrow().toDomain();
    }

    private List<NotificationEntity> orderAlerts() {
        return notifications.findAll().stream().filter(row -> ORDER_ALERT_CANDIDATE.equals(row.getSourceType())).toList();
    }

    private void replaceSourceCheck(boolean allowCandidate) {
        var sources = "'PAYMENT','RESTORE_AGING','RESTORE_HELD','REFUND_RECORDING'" + (allowCandidate ? ",'ORDER'" : "");
        jdbc.execute("alter table operations.outbox_alert_state drop constraint ck_outbox_alert_state_source, "
            + "add constraint ck_outbox_alert_state_source check (source in (" + sources + "))");
    }

    private static void assertConstraint(String sqlState, String constraint, Runnable write) {
        assertThatThrownBy(write::run).isInstanceOfSatisfying(DataIntegrityViolationException.class, violation ->
            assertThat(NestedExceptionUtils.getMostSpecificCause(violation)).isInstanceOfSatisfying(SQLException.class,
                cause -> {
                    assertThat(cause.getSQLState()).isEqualTo(sqlState);
                    assertThat(cause.getMessage()).contains(constraint);
                }));
    }

    private record Notice(long id, long sourceId, long recipientId) { }
}
