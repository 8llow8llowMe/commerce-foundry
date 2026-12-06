package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.notification.adapter.in.scheduler.ManualRefundAlertScheduler;
import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.ManualRefundAlertObservationClient;
import com.commercefoundry.domainlayer.notification.adapter.out.client.feign.NotificationRecipientClient;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertPushPort;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertStatePort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertIoProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.State;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "operations.notifications.manual-refund-alert.enabled=true",
    "operations.notifications.manual-refund-alert.initial-delay=1d",
    "commerce.messaging.enabled=false", "operations.jobs.worker.enabled=false", "operations.jobs.planner.enabled=false"
})
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ManualRefundAlertPostgresTest {
    private static final String LOCK = "operations-manual-refund-alert";
    private static final String SOURCE = "MANUAL_REFUND_RECONCILIATION";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @Autowired ManualRefundAlertScheduler scheduler;
    @Autowired ManualRefundAlertIoProcessor io;
    @Autowired ManualRefundAlertStateProcessor states;
    @Autowired ManualRefundAlertStatePort stateStore;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired DataSource dataSource;
    @MockitoBean NotificationRecipientClient recipients;
    @MockitoBean ManualRefundAlertObservationClient source;
    @MockitoBean ManualRefundAlertPushPort push;
    @MockitoBean Clock clock;
    @MockitoBean(name = "manualRefundAlertTicker") LongSupplier ticker;
    @MockitoSpyBean NotificationBatchInsertPort inserts;

    private Instant start;

    @BeforeEach
    void setup() {
        jdbc.update("delete from operations.manual_refund_alert_state");
        jdbc.update("delete from operations.notification where source_type = ?", SOURCE);
        // JDBC ShedLock은 한번 등록한 키를 기억한다. 앱 재시작 없이 테스트할 때는 행을 유지한다.
        jdbc.update("update operations.shedlock set lock_until = now() - interval '1 day' where name = ?", LOCK);
        // ShedLock의 JDBC 시계보다 표본 시계가 앞서면 최소 보유 시간이 0이어도 가상 시각까지 잠금이 유지된다.
        start = Instant.now().minusSeconds(15).truncatedTo(ChronoUnit.MICROS);
        when(clock.instant()).thenReturn(start);
        when(ticker.getAsLong()).thenReturn(0L);
        when(recipients.page(null, 100, "SETTLEMENT_READ")).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return Response.success(new NotificationRecipientClient.RecipientPage(List.of("7", "8")));
        });
    }

    @Test
    void separatesPermanentDivergenceFromOtherIncidentsAndPushesOnlyCommittedNotifications() {
        sample(1, 0, 1, 0, 1);
        scheduler.observe();
        assertThat(generation()).isEqualTo(1);
        assertThat(notificationCount()).isZero();
        verifyNoInteractions(push);

        doAnswer(call -> {
            List<Notification> saved = call.getArgument(0);
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(generation()).isEqualTo(2);
            assertThat(notificationCount()).isEqualTo(4);
            assertThat(saved).hasSize(4).allSatisfy(notification -> {
                assertThat(notification.sourceType()).isEqualTo(SOURCE);
                assertThat(notification.sourceId()).isEqualTo(notification.id());
                assertThat(notification.linkPath()).isEqualTo("/admin/payments/refund-reconciliations");
            });
            assertThat(saved).extracting(Notification::recipientMemberId, Notification::severity)
                .containsExactlyInAnyOrder(tuple(7L, NotificationSeverity.CRITICAL), tuple(8L, NotificationSeverity.CRITICAL),
                    tuple(7L, NotificationSeverity.WARNING), tuple(8L, NotificationSeverity.WARNING));
            assertThat(saved).filteredOn(n -> n.severity() == NotificationSeverity.CRITICAL)
                .allSatisfy(n -> assertThat(n.title()).contains("영구 불일치"));
            throw new IllegalStateException("synthetic post-commit delivery failure");
        }).doNothing().when(push).enqueue(anyList());

        sample(2, 1, 1, 0, 1);
        // 호출자 트랜잭션도 HTTP와 독립 저장 및 전달 사이에는 중단된다.
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            scheduler.observe();
            status.setRollbackOnly();
        });
        verify(push).enqueue(anyList());
        assertThat(notificationCount()).isEqualTo(4);

        sample(2, 2, 0, 0, 0);
        scheduler.observe();
        assertThat(generation()).isEqualTo(2);
        assertThat(notificationCount()).isEqualTo(4);

        sample(3, 3, 1, 0, 1);
        scheduler.observe();
        assertThat(generation()).isEqualTo(3);
        assertThat(notificationCount()).isEqualTo(4);

        sample(4, 4, 0, 0, 1);
        scheduler.observe();
        assertThat(generation()).isEqualTo(4);
        assertThat(notificationCount()).isEqualTo(6);
        assertThat(jdbc.queryForList("select title from operations.notification where severity = 'INFO' and source_type = ?", String.class, SOURCE))
            .hasSize(2).allSatisfy(title -> assertThat(title).contains("영구 불일치", "현재 없습니다"));
        assertThat(jdbc.queryForObject("select cleanup_alert_at is not null from operations.manual_refund_alert_state where id=1", Boolean.class))
            .isTrue();
    }

    @Test
    void retriesFailedStorageOfAnIdenticalSampleWithoutLeavingPartialStateOrDuplicateAlerts() {
        NotificationBatchInsertPort insertTarget = AopTestUtils.getUltimateTargetObject(inserts);
        sample(1, 0, 0, 0, 0);
        scheduler.observe();
        sample(2, 1, 1, 0, 0);

        doAnswer(call -> {
            call.callRealMethod();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(generation()).isEqualTo(2);
            assertThat(notificationCount()).isEqualTo(2);
            throw new IllegalStateException("synthetic failure after database flush");
        }).doCallRealMethod().when(insertTarget).insertAll(anyList());

        scheduler.observe();
        assertThat(generation()).isEqualTo(1);
        assertThat(notificationCount()).isZero();
        verifyNoInteractions(push);

        scheduler.observe();
        scheduler.observe();
        assertThat(generation()).isEqualTo(2);
        assertThat(notificationCount()).isEqualTo(2);
        verify(push).enqueue(anyList());
    }

    @Test
    void sourceFailureAndLockedWatermarkLeaveTheLastAcceptedStateForRetry() throws Exception {
        sample(1, 0, 0, 0, 0);
        scheduler.observe();
        when(source.observation()).thenReturn(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        scheduler.observe();
        assertThat(generation()).isEqualTo(1);
        verifyNoInteractions(push);

        sample(2, 1, 0, 1, 0);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var transaction = new TransactionTemplate(transactions);
            transaction.executeWithoutResult(status -> {
                jdbc.queryForObject("select id from operations.manual_refund_alert_state where id=1 for update", Short.class);
                var contender = executor.submit(scheduler::observe);
                try {
                    contender.get(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    contender.cancel(true);
                    throw new AssertionError("Existing row contention should fail without waiting for the lock", failure);
                }
            });
        }
        assertThat(generation()).isEqualTo(1);
        assertThat(notificationCount()).isZero();
        verify(source, times(3)).observation();
        verifyNoInteractions(push);

        scheduler.observe();
        assertThat(generation()).isEqualTo(2);
        assertThat(notificationCount()).isEqualTo(2);
        verify(push).enqueue(anyList());
    }

    @Test
    void restartDiscardsAnUnacceptedSampleAndBaselinesTheFirstAcceptedZero() {
        sample(1, 0, 1, 0, 0);
        scheduler.observe();
        sample(2, 1, 1, 0, 0);
        scheduler.observe();

        var restarted = new ManualRefundAlertFacade(io, states, clock, ticker);
        sample(2, 2, 0, 0, 0);
        restarted.observe();
        assertThat(generation()).isEqualTo(2);
        assertThat(notificationCount()).isEqualTo(2);

        sample(3, 3, 0, 0, 0);
        restarted.observe();
        assertThat(generation()).isEqualTo(3);
        assertThat(notificationCount()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select permanent_alert_at is not null from operations.manual_refund_alert_state where id=1", Boolean.class))
            .isTrue();

        sample(4, 4, 0, 0, 0);
        restarted.observe();
        assertThat(generation()).isEqualTo(4);
        assertThat(notificationCount()).isEqualTo(4);
        assertThat(jdbc.queryForObject("select permanent_alert_at is null from operations.manual_refund_alert_state where id=1", Boolean.class))
            .isTrue();
        verify(push, times(2)).enqueue(anyList());
    }

    @Test
    void competingFirstInsertCannotOverwriteTheCommittedBaseline() throws Exception {
        var checkedEmpty = new CountDownLatch(1);
        var committed = new CountDownLatch(1);
        var transaction = new TransactionTemplate(transactions);
        var winner = new State(start, 1, start, Map.of());
        var contender = new State(start.plusSeconds(1), 2, start.plusSeconds(1), Map.of());
        try (var executor = Executors.newSingleThreadExecutor()) {
            var losing = executor.submit(() -> transaction.executeWithoutResult(status -> {
                assertThat(stateStore.findLocked()).isEmpty();
                checkedEmpty.countDown();
                await(committed);
                stateStore.insertInitial(contender);
            }));
            try {
                assertThat(checkedEmpty.await(5, TimeUnit.SECONDS)).isTrue();
                transaction.executeWithoutResult(status -> stateStore.insertInitial(winner));
            } finally {
                committed.countDown();
            }
            assertThatThrownBy(() -> losing.get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(DataIntegrityViolationException.class);
        }
        assertThat(generation()).isEqualTo(1);
        assertThat(notificationCount()).isZero();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    @Test
    void upgradesExistingSchemaWithoutTouchingAnExistingNotification() throws Exception {
        sample(1, 0, 0, 0, 0);
        scheduler.observe();
        sample(2, 1, 1, 0, 0);
        scheduler.observe();
        assertThat(notificationCount()).isEqualTo(2);
        var saved = jdbc.queryForList("select id, title, recipient_member_id from operations.notification order by id");

        jdbc.execute("drop table operations.manual_refund_alert_state");
        try (var connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getDatabaseMajorVersion()).isEqualTo(17);
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("ddl/operations-manual-refund-alert-state.sql"));
        }
        assertThat(jdbc.queryForList("select id, title, recipient_member_id from operations.notification order by id")).isEqualTo(saved);
        assertThat(jdbc.queryForObject("select count(*) from operations.manual_refund_alert_state", Long.class)).isZero();

        sample(3, 2, 1, 0, 0);
        scheduler.observe();
        assertThat(generation()).isEqualTo(3);
        assertThat(notificationCount()).isEqualTo(2);
    }

    private void sample(long generation, long seconds, long permanent, long restoration, long cleanup) {
        var now = start.plusSeconds(seconds);
        when(clock.instant()).thenReturn(now);
        var wire = JSON.readTree("""
            {"dataHeader":{"success":true},"dataBody":{
                "observedAt":"%s","scanGeneration":%d,"permanentDivergence":%s,"restorationFailed":%s,"orderCleanupFailed":%s}}
            """.formatted(now, generation, bucket(permanent), bucket(restoration), bucket(cleanup)));
        when(source.observation()).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return ResponseEntity.ok(wire);
        });
    }

    private String bucket(long count) {
        String oldest = count == 0 ? "null" : '"' + start.toString() + '"';
        return "{\"count\":%d,\"oldestAt\":%s}".formatted(count, oldest);
    }

    private long generation() {
        return jdbc.queryForObject("select last_generation from operations.manual_refund_alert_state where id=1", Long.class);
    }

    private long notificationCount() {
        return jdbc.queryForObject("select count(*) from operations.notification where source_type = ?", Long.class, SOURCE);
    }
}
