package com.commercefoundry.domainlayer.conversation.adapter.out.persistence;

import static com.commercefoundry.domainlayer.conversation.adapter.out.persistence.ConversationRetentionFixture.ROUTINE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.CUSTOMER_DISPUTE;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason.LEGAL_REQUEST;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.CLOSED;
import static com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus.RESOLVED;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionBatchInfo.Counts;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationRetentionHoldsInfo.Placed;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.mapper.ConversationRetentionHoldMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.mapper.MessageMapperImpl;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionSchedulerUseCase;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRetentionStorePort;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationRetentionSchedulerFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionHoldProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject;
import com.commercefoundry.domainlayer.conversation.domain.model.ErasedMessageContent;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 상담 본문 보존 정리(#470)가 상태 전이 · 다른 실행 · 보류와 겹칠 때를 실제 두 연결로 본다.
 * 후보 조회와 잠금 사이의 틈은 시간 대신 저장소를 감싼 갈고리로 벌려 순서를 정하고, 기다리는 쪽은 {@code pg_locks} 로 확인한다.
 */
@DataJpaTest(showSql = false)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.type=com.zaxxer.hikari.HikariDataSource",
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import({SupportServiceFeaturesConfig.class, ConversationRetentionSchedulerFacade.class, ConversationRetentionProcessor.class,
    ConversationRetentionStoreAdapter.class, ConversationRetentionHoldProcessor.class, ConversationRetentionHoldRepositoryAdapter.class,
    ConversationRetentionHoldMapperImpl.class, ConversationRepositoryAdapter.class, ConversationMapperImpl.class, MessageRepositoryAdapter.class,
    MessageMapperImpl.class, ConversationRetentionRacePostgresTest.Config.class})
@Timeout(60)
class ConversationRetentionRacePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");

    private static final Instant NOW = Instant.parse("2030-06-15T03:00:00Z");
    private static final ConversationRetentionCutoffs CUTOFFS =
        ConversationRetentionCutoffs.at(NOW, Period.ofYears(3), Period.ofYears(1), Period.ofDays(30));
    private static final Instant EXPIRED = CUTOFFS.disputeRecord().minusSeconds(1);
    private static final String ERASED = ErasedMessageContent.forLocale(ConversationLocale.KO);
    private static final long OPERATOR = 99L;

    @Autowired ConversationRetentionSchedulerUseCase useCase;
    @Autowired ConversationRetentionHoldProcessor holds;
    @Autowired InterleavingStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    private ConversationRetentionFixture fixture;
    private TransactionTemplate otherTransaction;
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @TestConfiguration
    static class Config {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(1, 1);
        }

        @Bean
        @Primary
        InterleavingStore interleavingStore(ConversationRetentionStoreAdapter adapter) {
            return new InterleavingStore(adapter);
        }
    }

    @BeforeEach
    void seed() {
        otherTransaction = new TransactionTemplate(transactionManager);
        otherTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        fixture = new ConversationRetentionFixture(jdbc);
        fixture.clear();
        for (long id = 1; id <= 3; id++) {
            fixture.member(id).status(RESOLVED).customer(ROUTINE).ai("합성 답변").resolvedAt(EXPIRED).insert();
        }
    }

    @AfterEach
    void reset() {
        store.beforeLock.set(null);
        store.afterErase.set(null);
        executor.shutdownNow();
    }

    @Test
    @DisplayName("다른 트랜잭션이 잠근 대화는 기다리지 않고 건너뛰며 locked 로 세고, 다음 실행이 지운다")
    void skipsConversationsLockedByAnotherTransaction() {
        otherTransaction.executeWithoutResult(ignored -> {
            jdbc.queryForObject("select id from support.support_conversation where id = 2 for update", Long.class);

            // 잠금을 쥔 채로 끝나는 것이 기다리지 않았다는 증거다 — 정리는 REQUIRES_NEW 라 다른 연결을 쓴다
            assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(3, false, new Counts(4, 2, 0, 0, 0, 1)));
            assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
        });

        assertThat(erase().counts()).isEqualTo(new Counts(2, 1, 0, 0, 0, 0));
        assertAllErased();
    }

    @Test
    @DisplayName("후보로 고른 뒤 다시 열린 대화는 지우지 않는다")
    void keepsAConversationReopenedAfterItBecameACandidate() {
        store.beforeLock.set(() -> commit(
            "update support.support_conversation set status = 'AI_ACTIVE', open_member_id = member_id, version = version + 1 where id = 2"));

        assertThat(erase().counts()).isEqualTo(new Counts(4, 2, 0, 0, 1, 0));

        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
        assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(0, false, Counts.ZERO));
    }

    @Test
    @DisplayName("후보로 고른 뒤 새 종료 기록이 커밋되면 그 시각부터 다시 세어 지우지 않는다")
    void keepsAConversationThatEndedAgainAfterItBecameACandidate() {
        store.beforeLock.set(() -> otherTransaction.executeWithoutResult(ignored -> {
            jdbc.update("update support.support_conversation set status = 'CLOSED', version = version + 1 where id = 2");
            fixture.statusChanged(2, RESOLVED, CLOSED, NOW.minusSeconds(1));
        }));

        assertThat(erase().counts()).isEqualTo(new Counts(4, 2, 0, 0, 1, 0));

        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
        assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(0, false, Counts.ZERO));
    }

    @Test
    @DisplayName("단순 문의가 후보로 뽑힌 뒤 이관 기록이나 상담원 메시지가 커밋되면 3년으로 보고 지우지 않는다")
    void keepsAConversationHandedOffAfterItBecameACandidate() {
        fixture.clear();
        Instant pastMember = CUTOFFS.memberInquiry().minusSeconds(1);
        for (long id = 1; id <= 3; id++) {
            fixture.member(id).customer(ROUTINE).closedAt(pastMember).insert();
        }
        store.beforeLock.set(() -> otherTransaction.executeWithoutResult(ignored -> {
            fixture.member(1).cancelledHandoff(pastMember);
            jdbc.update("update support.support_conversation set last_seq = 2, version = version + 1 where id = 2");
            jdbc.update("""
                insert into support.support_message (id, created_at, updated_at, conversation_id, seq, author_type, author_member_id, status, client_message_id, content)
                select id + 500000, created_at, updated_at, conversation_id, 2, 'AGENT', 99, status, '00000000-0000-4000-8000-000000000002', '합성 상담원 답변'
                from support.support_message where conversation_id = 2
                """);
        }));

        assertThat(erase().counts()).isEqualTo(new Counts(1, 0, 1, 0, 2, 0));

        assertThat(fixture.contents(1)).containsExactly(ROUTINE);
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 상담원 답변");
        assertThat(fixture.contents(3)).containsExactly(ERASED);
    }

    @Test
    @DisplayName("지운 뒤 커밋하기 전까지 대화 행을 쥐고 있어, 상담 쓰기의 NOWAIT 잠금은 기다리지 않고 실패한다")
    void holdsTheConversationRowUntilCommit() {
        var attempted = new AtomicReference<Throwable>();
        store.afterErase.set(() -> attempted.set(catchThrowable(() -> otherTransaction.executeWithoutResult(
            ignored -> jdbc.queryForObject("select id from support.support_conversation where id = 2 for update nowait", Long.class)))));

        assertThat(erase().counts().conversations()).isEqualTo(3);

        // 55P03 lock_not_available — 드라이버 상태로 본다. 스프링은 이 상태를 잠금 예외로 옮기지 않는다
        assertThat(attempted.get()).rootCause().isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getSQLState()).isEqualTo("55P03"));
    }

    @Test
    @DisplayName("지우는 문장 자신도 열린 대화의 본문은 바꾸지 않는다")
    void theStatementItselfSkipsOpenConversations() {
        commit("update support.support_conversation set status = 'AI_ACTIVE', open_member_id = member_id, version = version + 1 where id = 2");

        Integer erased = otherTransaction.execute(ignored -> store.eraseContents(List.of(1L, 2L, 3L), ConversationLocale.KO, NOW));

        assertThat(erased).isEqualTo(4);
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
    }

    @Test
    @DisplayName("후보로 고른 뒤 다른 실행이 먼저 지우면 아무것도 세지 않는다")
    void countsNothingWhenAnotherRunErasedTheCandidatesFirst() {
        var first = new AtomicReference<ConversationRetentionBatchInfo>();
        store.beforeLock.set(() -> first.set(erase()));

        assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(3, false, Counts.ZERO));

        assertThat(first.get().counts()).isEqualTo(new Counts(6, 3, 0, 0, 0, 0));
        assertAllErased();
    }

    @Test
    @DisplayName("두 실행이 같은 후보를 고르고 동시에 잠가도 합계는 한 번분이다")
    void twoConcurrentRunsEraseOnce() throws Exception {
        var bothSelected = new CyclicBarrier(2);
        store.everyTime = true;
        store.beforeLock.set(() -> await(bothSelected));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(this::erase);
            var second = executor.submit(this::erase);
            Counts total = first.get(30, SECONDS).counts().plus(second.get(30, SECONDS).counts());

            assertThat(total.messages()).isEqualTo(6);
            assertThat(total.conversations()).isEqualTo(3);
            assertThat(total.retained()).isZero();
        } finally {
            store.everyTime = false;
        }
        assertAllErased();
    }

    @Test
    @DisplayName("보류가 먼저 잠그면 커밋 전에는 잠긴 대화로 건너뛰고, 커밋 뒤에는 후보에서 빠진다")
    void aHoldThatLocksFirstWins() throws Exception {
        try (var placing = new Held(() -> place(2))) {
            // 보류가 행을 쥔 채로 정리가 끝난다 — 정리는 기다리지 않는다
            assertThat(erase().counts()).isEqualTo(new Counts(4, 2, 0, 0, 0, 1));
            placing.commit();
        }

        assertThat(holds.get(2).contentErased()).isFalse();
        assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(0, false, Counts.ZERO));
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
    }

    @Test
    @DisplayName("후보로 고른 뒤 보류가 커밋되면 잠근 뒤 다시 보고 남기며 retained 로 센다")
    void keepsAConversationHeldAfterItBecameACandidate() {
        var placed = new AtomicReference<Placed>();
        store.beforeLock.set(() -> placed.set(get(executor.submit(() -> place(2)))));

        assertThat(erase()).isEqualTo(new ConversationRetentionBatchInfo(3, false, new Counts(4, 2, 0, 0, 1, 0)));

        assertThat(placed.get().created()).isTrue();
        assertThat(placed.get().state().contentErased()).isFalse();
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
    }

    @Test
    @DisplayName("정리가 먼저 잠그면 보류는 기다렸다가 저장되고, 이미 지운 본문이 있다고 알린다")
    void aHoldThatWaitsForTheErasureReportsTheErasedContent() {
        var waiting = new AtomicReference<Future<Placed>>();
        store.afterErase.set(() -> waiting.set(submitAndAwaitLock(() -> place(2))));

        assertThat(erase().counts()).isEqualTo(new Counts(6, 3, 0, 0, 0, 0));

        Placed placed = get(waiting.get());
        assertThat(placed.created()).isTrue();
        assertThat(placed.state().activeHold()).isPresent();
        assertThat(placed.state().contentErased()).isTrue();
        assertAllErased();
    }

    @Test
    @DisplayName("기다리던 정리 묶음이 롤백되면 본문이 남은 채 보류되고, 그 뒤로는 지우지 않는다")
    void aHoldThatWaitsForARolledBackErasureKeepsTheContent() {
        var waiting = new AtomicReference<Future<Placed>>();
        store.afterErase.set(() -> {
            waiting.set(submitAndAwaitLock(() -> place(2)));
            throw new IllegalStateException("synthetic rollback");
        });

        assertThat(catchThrowable(this::erase)).isInstanceOf(IllegalStateException.class).hasMessage("synthetic rollback");

        assertThat(get(waiting.get()).state().contentErased()).isFalse();
        assertThat(erase().counts()).isEqualTo(new Counts(4, 2, 0, 0, 0, 0));
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
    }

    @Test
    @DisplayName("같은 대화에 동시에 걸면 하나만 저장된다 — 뒤의 요청은 기다렸다가 같은 사유면 첫 보류를, 다른 사유면 SUPPORT_032 를 받는다")
    void concurrentHoldsStoreOne() throws Exception {
        try (var first = new Held(() -> place(2))) {
            var same = submitAndAwaitLock(() -> place(2));
            var different = submitAndAwaitLock(() -> holds.place(2, LEGAL_REQUEST, OPERATOR), 2);
            first.commit();

            assertThat(get(same).created()).isFalse();
            assertRejected(different, ConversationErrorCode.RETENTION_HOLD_CONFLICT);
        }

        assertThat(fixture.rows("support_conversation_retention_hold")).singleElement()
            .satisfies(row -> assertThat(row).containsEntry("reason", "CUSTOMER_DISPUTE").containsEntry("active_conversation_id", 2L));
    }

    @Test
    @DisplayName("트랜잭션 상한 안에 잠금이 풀리지 않으면 SUPPORT_012 이고 아무것도 저장하지 않으며, 풀린 뒤 다시 하면 걸린다")
    void aHoldGivesUpAfterTheTransactionTimeout() {
        otherTransaction.executeWithoutResult(ignored -> {
            jdbc.queryForObject("select id from support.support_conversation where id = 2 for update", Long.class);
            long startedAt = System.nanoTime();

            assertRejected(submitAndAwaitLock(() -> place(2)), ConversationErrorCode.LOCK_UNAVAILABLE);

            assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).as("바로 실패하지 않고 기다렸다").isGreaterThan(Duration.ofSeconds(3));
            assertThat(fixture.rows("support_conversation_retention_hold")).isEmpty();
        });

        assertThat(place(2).created()).isTrue();
    }

    @Test
    @DisplayName("지우는 문장 자신도 보류한 대화의 본문은 바꾸지 않는다")
    void theStatementItselfSkipsHeldConversations() {
        place(2);

        Integer erased = otherTransaction.execute(ignored -> store.eraseContents(List.of(1L, 2L, 3L), ConversationLocale.KO, NOW));

        assertThat(erased).isEqualTo(4);
        assertThat(fixture.contents(2)).containsExactly(ROUTINE, "합성 답변");
    }

    private Placed place(long conversationId) {
        return holds.place(conversationId, CUSTOMER_DISPUTE, OPERATOR);
    }

    /** 다른 연결에서 시작하고, 앞선 트랜잭션의 행 잠금을 실제로 기다릴 때까지 본다. */
    private <T> Future<T> submitAndAwaitLock(Callable<T> work) {
        return submitAndAwaitLock(work, 1);
    }

    private <T> Future<T> submitAndAwaitLock(Callable<T> work, long waiters) {
        Future<T> submitted = executor.submit(work);
        Awaitility.await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(20))
            .until(() -> jdbc.queryForObject("select count(*) from pg_locks where not granted", Long.class) == waiters);
        assertThat(submitted.isDone()).isFalse();
        return submitted;
    }

    private static <T> T get(Future<T> future) {
        try {
            return future.get(10, SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void assertRejected(Future<?> future, ConversationErrorCode code) {
        assertThatExceptionOfType(ExecutionException.class).isThrownBy(() -> future.get(10, SECONDS)).havingCause()
            .isInstanceOfSatisfying(ConversationException.class, exception -> assertThat(exception.getErrorCode()).isEqualTo(code));
    }

    private ConversationRetentionBatchInfo erase() {
        return useCase.eraseBatch(CUTOFFS, 0, 100);
    }

    private void commit(String sql) {
        otherTransaction.executeWithoutResult(ignored -> assertThat(jdbc.update(sql)).isOne());
    }

    private void assertAllErased() {
        for (long id = 1; id <= 3; id++) {
            assertThat(fixture.contents(id)).containsExactly(ERASED, ERASED);
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(20, SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 다른 스레드의 트랜잭션에서 작업을 끝내고 커밋하지 않은 채 잡아 둔다. */
    private final class Held implements AutoCloseable {
        private final CountDownLatch release = new CountDownLatch(1);
        private final Future<?> transaction;

        private Held(Runnable work) throws Exception {
            var entered = new CountDownLatch(1);
            transaction = executor.submit(() -> otherTransaction.executeWithoutResult(ignored -> {
                work.run();
                entered.countDown();
                try {
                    assertThat(release.await(30, SECONDS)).isTrue();
                } catch (InterruptedException exception) {
                    throw new IllegalStateException(exception);
                }
            }));
            if (!entered.await(10, SECONDS)) {
                transaction.get(1, SECONDS);
            }
        }

        private void commit() throws Exception {
            release.countDown();
            transaction.get(10, SECONDS);
        }

        @Override
        public void close() {
            release.countDown();
        }
    }

    /** 후보 조회와 잠금 사이에 다른 트랜잭션을 끼운다. 기본은 한 번만이라 갈고리 안의 정리는 그대로 지나간다. */
    @RequiredArgsConstructor
    static class InterleavingStore implements ConversationRetentionStorePort {
        private final ConversationRetentionStoreAdapter delegate;
        private final AtomicReference<Runnable> beforeLock = new AtomicReference<>();
        private final AtomicReference<Runnable> afterErase = new AtomicReference<>();
        private volatile boolean everyTime;

        @Override
        public List<ConversationRetentionSubject> lockSubjects(Collection<Long> conversationIds) {
            Runnable interleaved = everyTime ? beforeLock.get() : beforeLock.getAndSet(null);
            if (interleaved != null) {
                interleaved.run();
            }
            return delegate.lockSubjects(conversationIds);
        }

        @Override
        public List<Long> findCandidateIds(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit) {
            return delegate.findCandidateIds(cutoffs, afterConversationId, limit);
        }

        @Override
        public List<ConversationRetentionSubject> findSubjects(Collection<Long> conversationIds) {
            return delegate.findSubjects(conversationIds);
        }

        @Override
        public Map<Long, List<String>> findCustomerContents(Collection<Long> conversationIds) {
            return delegate.findCustomerContents(conversationIds);
        }

        @Override
        public int eraseContents(Collection<Long> conversationIds, ConversationLocale locale, Instant erasedAt) {
            int erased = delegate.eraseContents(conversationIds, locale, erasedAt);
            Runnable interleaved = afterErase.getAndSet(null);
            if (interleaved != null) {
                interleaved.run();
            }
            return erased;
        }

        @Override
        public long countUndated() {
            return delegate.countUndated();
        }
    }
}
