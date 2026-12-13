package com.commercefoundry.domainlayer.notification.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.adapter.in.admin.controller.NotificationAdminController;
import com.commercefoundry.domainlayer.notification.adapter.in.admin.dto.item.NotificationAdminItem;
import com.commercefoundry.domainlayer.notification.adapter.in.admin.presenter.NotificationAdminPresenter;
import com.commercefoundry.domainlayer.notification.adapter.in.scheduler.LowStockAlertScheduler;
import com.commercefoundry.domainlayer.notification.adapter.out.lock.LowStockAlertLockAdapter;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.NotificationRepositoryAdapter;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationErrorCode;
import com.commercefoundry.domainlayer.notification.application.exception.NotificationException;
import com.commercefoundry.domainlayer.notification.application.port.in.NotificationAdminUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.NotificationAdminProcessor;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.global.properties.LowStockAlertProperties;
import com.commercefoundry.global.properties.NotificationProperties;
import com.commercefoundry.security.principal.MemberPrincipal;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbc.JdbcLockProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 품절 임박 정기 점검(#229) PostgreSQL 흐름 — 생성 DDL 스냅숏을 validate 하고, 실제 JDBC ShedLock({@code operations-low-stock-alert})과
 * PostgreSQL 커밋 · 호출자 트랜잭션 중단 · 어드민 알림 조회와 읽음을 확인한다.
 */
@SpringJUnitConfig({LowStockAlertFlowConfig.class, LowStockAlertPostgresTest.PostgresConfig.class})
@Testcontainers
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.data.jpa.repositories.enabled=false", "spring.datasource.hikari.maximum-pool-size=4",
    "spring.datasource.hikari.data-source-properties.logServerErrorDetail=false",
    "operations.notifications.low-stock-alert.enabled=true"
})
@Execution(ExecutionMode.SAME_THREAD)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LowStockAlertPostgresTest {
    private static final String LOCK_NAME = "operations-low-stock-alert";
    private static final long SKU_ID = 11L;
    private static final long RECIPIENT = 7L;
    private static final long OTHER_RECIPIENT = 8L;
    private static final long NON_RECIPIENT = 9L;

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/operations-schema.sql");

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired LowStockAlertScheduler scheduler;
    @Autowired LowStockAlertProperties properties;
    @Autowired NotificationAdminUseCase inbox;
    @Autowired NotificationAdminController inboxController;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired LowStockAlertFlowConfig.SampleClock clock;
    @Autowired @Qualifier("lowStockAlertTicker") LowStockAlertFlowConfig.SampleTicker ticker;
    @Autowired LowStockAlertFlowConfig.ScriptedSource source;
    @Autowired LowStockAlertFlowConfig.ScriptedRecipients recipients;
    @Autowired LowStockAlertFlowConfig.RecordingStreams streams;
    @Autowired LowStockAlertFlowConfig.CountingPush delivery;
    @MockitoBean NotificationProperties notificationProperties;
    @MockitoBean(name = "notificationStreamTaskScheduler") TaskScheduler notificationStreamTaskScheduler;

    @BeforeEach
    void clear() {
        jdbc.update("delete from operations.low_stock_alert_sku");
        jdbc.update("delete from operations.low_stock_alert_state");
        jdbc.update("delete from operations.notification");
        // 행은 남긴다 — JdbcLockProvider 는 이미 INSERT 한 락 이름을 기억한다.
        expireLease();
        clock.now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        ticker.now = 0;
        source.reset();
        streams.reset();
        recipients.calls.set(0);
        recipients.ids = () -> List.of(RECIPIENT, OTHER_RECIPIENT);
        delivery.batches.set(0);
    }

    @Test
    void realShedLockAndPostgresCommitSurviveSuspendedCallerRollbackAndDeliverAfterCommit() throws Exception {
        source.serve(clock.now, List.of(11L, 12L));
        streams.expect(2);
        new TransactionTemplate(transactions).executeWithoutResult(outer -> {
            scheduler.observe();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            outer.setRollbackOnly();
        });
        assertThat(streams.await()).as("committed SSE delivery").isTrue();
        assertThat(source.calledInTransaction).containsOnly(false);
        assertThat(streams.pushedInTransaction).containsOnly(false);
        assertThat(streams.pushed).extracting(Notification::recipientMemberId).containsExactlyInAnyOrder(RECIPIENT, OTHER_RECIPIENT);
        assertThat(jdbc.queryForList("select recipient_member_id from operations.notification order by recipient_member_id", Long.class))
            .containsExactly(RECIPIENT, OTHER_RECIPIENT);
        assertThat(trackedIds()).containsExactly(11L, 12L);
        assertThat(jdbc.queryForObject("select count(*) from operations.shedlock where name = ?", Long.class, LOCK_NAME)).isEqualTo(1L);
    }

    @Test
    void inboxPreservesReadAlertsAndAddsOneWarningPerRecipientWhenResolvedSkuReturns() throws Exception {
        Instant firstObservedAt = clock.now;
        Duration period = Duration.ofMinutes(10);
        List<Long> lowStock = List.of(SKU_ID);
        streams.expect(4);
        observeAt(firstObservedAt, lowStock);

        var originalItems = inboxItems(RECIPIENT);
        var otherOriginalItems = inboxItems(OTHER_RECIPIENT);
        assertThat(originalItems).hasSize(1);
        assertThat(otherOriginalItems).hasSize(1);
        var original = originalItems.getFirst();
        var otherOriginal = otherOriginalItems.getFirst();
        assertThat(original.read()).isFalse();
        assertThat(otherOriginal.read()).isFalse();
        assertThat(inbox.unreadCount(RECIPIENT).count()).isOne();
        long originalId = Long.parseLong(original.notificationId());
        Instant readAt = firstObservedAt.plusSeconds(1);
        assertThatThrownBy(() -> inbox.markRead(originalId, OTHER_RECIPIENT, readAt))
            .isInstanceOfSatisfying(NotificationException.class, exception ->
                assertThat(exception.getErrorCode()).isEqualTo(NotificationErrorCode.NOT_FOUND));
        var marked = inbox.markRead(originalId, RECIPIENT, readAt);
        assertThat(marked.notificationId()).isEqualTo(original.notificationId());
        assertThat(marked.read()).isTrue();

        observeAt(firstObservedAt.plus(period), lowStock);
        assertOriginalInbox(marked, otherOriginal);

        Instant firstMissingAt = firstObservedAt.plus(period.multipliedBy(2));
        observeAt(firstMissingAt, List.of());
        assertThat(jdbc.queryForObject("select missing_since from operations.low_stock_alert_sku where sku_id = ?", Timestamp.class, SKU_ID).toInstant())
            .isEqualTo(firstMissingAt);
        assertOriginalInbox(marked, otherOriginal);

        Instant resolvedAt = firstMissingAt.plus(properties.resolveAfter());
        observeAt(resolvedAt.minus(1, ChronoUnit.MICROS), List.of());
        assertThat(trackedIds()).containsExactly(SKU_ID);
        observeAt(resolvedAt, List.of());
        assertThat(trackedIds()).isEmpty();
        assertOriginalInbox(marked, otherOriginal);
        assertThat(delivery.batches).hasValue(1);

        Instant returnedAt = resolvedAt.plus(period);
        observeAt(returnedAt, lowStock);
        assertThat(trackedIds()).containsExactly(SKU_ID);
        var newWarning = assertNewWarning(RECIPIENT, marked);
        var otherNewWarning = assertNewWarning(OTHER_RECIPIENT, otherOriginal);
        assertThat(List.of(newWarning.notificationId(), otherNewWarning.notificationId(), marked.notificationId(), otherOriginal.notificationId()))
            .doesNotHaveDuplicates();

        observeAt(returnedAt.plus(period), lowStock);
        assertThat(inboxItems(RECIPIENT)).containsExactly(newWarning, marked);
        assertThat(inboxItems(OTHER_RECIPIENT)).containsExactly(otherNewWarning, otherOriginal);
        assertThat(inbox.unreadCount(RECIPIENT).count()).isOne();
        assertThat(inbox.unreadCount(OTHER_RECIPIENT).count()).isEqualTo(2);
        assertThat(inboxItems(NON_RECIPIENT)).isEmpty();
        assertThat(inbox.unreadCount(NON_RECIPIENT).count()).isZero();
        assertThat(streams.await()).isTrue();
        assertThat(delivery.batches).hasValue(2);
    }

    @Test
    void currentRecipientsChangeWithoutRemovingOrBackfillingTheOwnInbox() throws Exception {
        Instant firstObservedAt = clock.now;
        Duration period = Duration.ofMinutes(10);
        streams.expect(5);
        observeAt(firstObservedAt, List.of(SKU_ID));

        var original = inboxItems(RECIPIENT).getFirst();
        var otherOriginal = inboxItems(OTHER_RECIPIENT).getFirst();
        long originalId = Long.parseLong(original.notificationId());

        // 대표가 매니저가 된 뒤의 Auth 응답에는 계속 대표인 다른 운영자만 남는다.
        recipients.ids = () -> List.of(OTHER_RECIPIENT);
        observeAt(firstObservedAt.plus(period), List.of(SKU_ID, 12L));
        var otherOnly = assertNewWarning(OTHER_RECIPIENT, otherOriginal);
        long otherOnlyId = Long.parseLong(otherOnly.notificationId());
        assertThatThrownBy(() -> asRecipient(MemberRole.CUSTOMER, member -> inboxController.list(member, 0, 10)))
            .isInstanceOf(AccessDeniedException.class);
        var marked = asRecipient(MemberRole.MANAGER, member -> {
            assertThat(inboxController.list(member, 0, 10).getBody().dataBody().contents()).containsExactly(original);
            assertThat(inboxController.unreadCount(member).getBody().dataBody().count()).isOne();
            assertThatThrownBy(() -> inboxController.markRead(member, otherOnlyId))
                .isInstanceOfSatisfying(NotificationException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(NotificationErrorCode.NOT_FOUND));
            var result = inboxController.markRead(member, originalId).getBody().dataBody();
            assertThat(result.notificationId()).isEqualTo(original.notificationId());
            assertThat(result.read()).isTrue();
            assertThat(inboxController.unreadCount(member).getBody().dataBody().count()).isZero();
            return result;
        });
        var readAt = jdbc.queryForObject("select read_at from operations.notification where id = ?", Timestamp.class, originalId);
        assertThat(readAt).isNotNull();
        assertThat(inboxItems(OTHER_RECIPIENT)).containsExactly(otherOnly, otherOriginal);

        // 수신 자격이 돌아와도 같은 관측 대상만으로는 지난 알림이 추가되지 않는다.
        recipients.ids = () -> List.of(RECIPIENT, OTHER_RECIPIENT);
        observeAt(firstObservedAt.plus(period.multipliedBy(2)), List.of(SKU_ID, 12L));
        assertThat(inboxItems(RECIPIENT)).containsExactly(marked);
        assertThat(inboxItems(OTHER_RECIPIENT)).containsExactly(otherOnly, otherOriginal);
        assertThat(delivery.batches).hasValue(2);

        observeAt(firstObservedAt.plus(period.multipliedBy(3)), List.of(SKU_ID, 12L, 13L));
        var restoredWarning = assertNewWarning(RECIPIENT, marked);
        assertThat(restoredWarning.title()).contains("옵션 1개가 새로");
        var restoredInbox = asRecipient(MemberRole.OWNER, member -> inboxController.list(member, 0, 10).getBody().dataBody().contents());
        assertThat(restoredInbox).containsExactly(restoredWarning, marked);
        var otherItems = inboxItems(OTHER_RECIPIENT);
        assertThat(otherItems).hasSize(3);
        assertThat(otherItems.subList(1, 3)).containsExactly(otherOnly, otherOriginal);
        assertThat(inbox.unreadCount(RECIPIENT).count()).isOne();
        assertThat(jdbc.queryForObject("select read_at from operations.notification where id = ?", Timestamp.class, originalId)).isEqualTo(readAt);
        assertThat(recipients.calls).hasValue(4);
        assertThat(delivery.batches).hasValue(3);
        assertThat(streams.await()).isTrue();
        assertThat(streams.pushed).extracting(Notification::id).containsExactlyInAnyOrder(originalId, otherOnlyId,
            Long.parseLong(otherOriginal.notificationId()), Long.parseLong(restoredWarning.notificationId()),
            Long.parseLong(otherItems.getFirst().notificationId()));
    }

    @Test
    void heldLeaseSkipsWholeScanThenExpiredLeaseRunsAgain() throws Exception {
        source.serve(clock.now, List.of(11L));
        holdLease(Instant.now().plus(Duration.ofMinutes(10)));
        scheduler.observe();
        assertThat(recipients.calls).hasValue(0);
        assertThat(source.cursors).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from operations.low_stock_alert_state", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from operations.notification", Long.class)).isZero();

        streams.expect(2);
        run();
        assertThat(streams.await()).isTrue();
        assertThat(recipients.calls).hasValue(1);
        assertThat(trackedIds()).containsExactly(11L);
        assertThat(jdbc.queryForObject("select count(*) from operations.notification", Long.class)).isEqualTo(2L);
    }

    @Test
    void overlappingTickAndReplayPublishOnlyTheWinningObservation() throws Exception {
        Instant observedAt = clock.now;
        source.serve(observedAt, List.of(SKU_ID));
        streams.expect(2);
        var enteredRecipientLookup = new CountDownLatch(1);
        var releaseRecipientLookup = new CountDownLatch(1);
        recipients.ids = () -> {
            enteredRecipientLookup.countDown();
            try {
                assertThat(releaseRecipientLookup.await(10, TimeUnit.SECONDS)).as("release first scheduler run").isTrue();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while holding the first scheduler run", exception);
            }
            return List.of(RECIPIENT, OTHER_RECIPIENT);
        };

        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(scheduler::observe);
            try {
                assertThat(enteredRecipientLookup.await(10, TimeUnit.SECONDS)).as("first scheduler acquired the lease").isTrue();
                scheduler.observe();
                assertThat(recipients.calls).hasValue(1);
                assertThat(source.cursors).isEmpty();
                assertThat(trackedIds()).isEmpty();
                assertThat(delivery.batches).hasValue(0);
            } finally {
                releaseRecipientLookup.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }

        assertThat(streams.await()).isTrue();
        var original = inboxItems(RECIPIENT);
        var otherOriginal = inboxItems(OTHER_RECIPIENT);
        assertThat(original).hasSize(1);
        assertThat(otherOriginal).hasSize(1);
        assertThat(trackedIds()).containsExactly(SKU_ID);

        // 같은 관측 시각으로 다른 SKU 가 들어와도 새 스캔으로 받아들이지 않는다.
        clock.now = observedAt.plusSeconds(1);
        source.serve(observedAt, List.of(SKU_ID, 12L));
        run();
        assertThat(recipients.calls).hasValue(2);
        assertThat(source.cursors).containsExactly(0L, 0L);
        assertThat(trackedIds()).containsExactly(SKU_ID);
        assertThat(inboxItems(RECIPIENT)).isEqualTo(original);
        assertThat(inboxItems(OTHER_RECIPIENT)).isEqualTo(otherOriginal);
        assertThat(delivery.batches).hasValue(1);
        assertThat(jdbc.queryForObject("select last_accepted_local_at from operations.low_stock_alert_state", Timestamp.class).toInstant())
            .isEqualTo(observedAt);
        assertThat(streams.pushed).extracting(Notification::id).containsExactlyInAnyOrder(
            Long.parseLong(original.getFirst().notificationId()), Long.parseLong(otherOriginal.getFirst().notificationId()));
    }

    @Test
    void onlySkuReturningAfterItsOwnResolutionAddsToTheWarningCount() throws Exception {
        long crossingSku = 12L;
        var bothLow = List.of(SKU_ID, crossingSku);
        var oneLow = List.of(SKU_ID);
        Instant initial = clock.now;
        Instant firstMissing = initial.plusSeconds(1);
        Instant firstResolution = firstMissing.plus(properties.resolveAfter());
        streams.expect(4);
        observeAt(initial, bothLow);
        var original = inboxItems(RECIPIENT).getFirst();
        var otherOriginal = inboxItems(OTHER_RECIPIENT).getFirst();

        // 기준 초과로 빠진 SKU 가 해소 직전에 다시 후보에 들면 부재 기록만 지운다.
        observeAt(firstMissing, oneLow);
        assertThat(jdbc.queryForList("select sku_id from operations.low_stock_alert_sku where missing_since is not null", Long.class))
            .containsExactly(crossingSku);
        observeAt(firstResolution.minus(1, ChronoUnit.MICROS), bothLow);
        assertThat(trackedIds()).containsExactly(SKU_ID, crossingSku);
        assertThat(jdbc.queryForObject("select count(*) from operations.low_stock_alert_sku where missing_since is not null", Long.class)).isZero();
        assertThat(inboxItems(RECIPIENT)).containsExactly(original);
        assertThat(inboxItems(OTHER_RECIPIENT)).containsExactly(otherOriginal);

        Instant nextMissing = firstResolution.plusSeconds(1);
        Instant nextResolution = nextMissing.plus(properties.resolveAfter());
        observeAt(nextMissing, oneLow);
        observeAt(nextResolution.minus(1, ChronoUnit.MICROS), oneLow);
        assertThat(trackedIds()).containsExactly(SKU_ID, crossingSku);
        observeAt(nextResolution, oneLow);
        assertThat(trackedIds()).containsExactly(SKU_ID);
        assertThat(delivery.batches).hasValue(1);

        observeAt(nextResolution.plusSeconds(1), bothLow);
        assertThat(trackedIds()).containsExactly(SKU_ID, crossingSku);
        for (var warning : List.of(assertNewWarning(RECIPIENT, original), assertNewWarning(OTHER_RECIPIENT, otherOriginal))) {
            assertThat(warning.title()).isEqualTo("품절 임박 상품 옵션 1개가 새로 생겼습니다. 재고를 확인해 주세요.");
        }
        assertThat(streams.await()).isTrue();
        assertThat(delivery.batches).hasValue(2);
    }

    private void observeAt(Instant observedAt, List<Long> skuIds) {
        clock.now = observedAt;
        source.serve(observedAt, skuIds);
        run();
        assertThat(jdbc.queryForObject("select last_observed_at from operations.low_stock_alert_state", Timestamp.class).toInstant())
            .as("accepted observation at %s", observedAt).isEqualTo(observedAt);
    }

    private List<NotificationAdminItem> inboxItems(long recipient) {
        return inbox.list(recipient, 0, 10).contents();
    }

    private <T> T asRecipient(MemberRole role, Function<MemberPrincipal, T> action) {
        var previous = SecurityContextHolder.getContext();
        var member = new MemberPrincipal(RECIPIENT, role, "synthetic-low-stock-inbox", clock.now);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(member, null, List.of(new SimpleGrantedAuthority(role.authority()))));
        SecurityContextHolder.setContext(context);
        try {
            return action.apply(member);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    private void assertOriginalInbox(NotificationAdminItem marked, NotificationAdminItem otherOriginal) {
        assertThat(inboxItems(RECIPIENT)).containsExactly(marked);
        assertThat(inbox.unreadCount(RECIPIENT).count()).isZero();
        assertThat(inboxItems(OTHER_RECIPIENT)).containsExactly(otherOriginal);
        assertThat(inbox.unreadCount(OTHER_RECIPIENT).count()).isOne();
    }

    private NotificationAdminItem assertNewWarning(long recipient, NotificationAdminItem original) {
        var items = inboxItems(recipient);
        assertThat(items).hasSize(2);
        var warning = items.getFirst();
        assertThat(items.getLast()).isEqualTo(original);
        assertThat(warning.kind().code()).isEqualTo("LOW_STOCK");
        assertThat(warning.severity().code()).isEqualTo("WARNING");
        assertThat(warning.read()).isFalse();
        return warning;
    }

    /** 시험 시계를 앞으로 민 점검은 lease 를 그 시각까지 남기므로, 다음 점검 전에 실제 lease 를 지난 시각으로 돌린다. */
    private void run() {
        expireLease();
        scheduler.observe();
    }

    private int expireLease() {
        return jdbc.update("update operations.shedlock set lock_until = ? where name = ?", Timestamp.from(Instant.now().minusSeconds(1)), LOCK_NAME);
    }

    private void holdLease(Instant until) {
        if (jdbc.update("update operations.shedlock set lock_until = ? where name = ?", Timestamp.from(until), LOCK_NAME) == 0) {
            jdbc.update("insert into operations.shedlock (name, lock_until, locked_at, locked_by) values (?, ?, ?, ?)", LOCK_NAME, Timestamp.from(until),
                Timestamp.from(Instant.now()), "other-instance");
        }
    }

    private List<Long> trackedIds() {
        return jdbc.queryForList("select sku_id from operations.low_stock_alert_sku order by sku_id", Long.class);
    }

    /** 실제 어드민 알림 조회 구현과 운영과 같은 ShedLock 테이블을 사용한다. */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableMethodSecurity
    @Import({LowStockAlertLockAdapter.class, NotificationAdminController.class, NotificationAdminFacade.class, NotificationAdminProcessor.class,
        NotificationAdminPresenter.class, NotificationRepositoryAdapter.class})
    static class PostgresConfig {
        @Bean
        LockProvider lowStockLockProvider(DataSource dataSource) {
            return new JdbcLockProvider(dataSource, "operations.shedlock");
        }
    }
}
