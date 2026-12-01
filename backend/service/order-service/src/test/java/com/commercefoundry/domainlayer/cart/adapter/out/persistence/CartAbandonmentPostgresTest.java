package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.commercefoundry.domainlayer.cart.adapter.out.event.CartAbandonmentTriggerAdapter;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.outbox.OutboxRow;
import com.commercefoundry.messaging.outbox.OutboxStore;
import com.commercefoundry.messaging.publish.EventPublisher;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 실제 order outbox 저장소까지만 구동한다. 상태와 장바구니는 합성 fixture로 준비한다. */
@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=orders",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false",
    "commerce.messaging.enabled=false"
})
@Import({
    OrderServiceFeaturesConfig.class,
    CartAbandonmentProcessor.class,
    CartAbandonmentStoreAdapter.class,
    CartAbandonmentTriggerAdapter.class,
    JpaOutboxStore.class,
    CartAbandonmentPostgresTest.Config.class
})
class CartAbandonmentPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final long MEMBER = 101L;
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final Duration IDLE_FOR = Duration.ofHours(2);
    private static final Instant CUTOFF = NOW.minus(IDLE_FOR);
    private static final UUID GENERATION = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID NEXT_GENERATION = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Autowired
    private CartAbandonmentProcessor processor;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OutboxStore outbox;

    @Autowired
    private EventEnvelopeCodec codec;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @BeforeEach
    void clearFixtures() {
        jdbc.update("delete from orders.cart_abandonment_state");
        jdbc.update("delete from orders.cart_item");
        jdbc.update("delete from orders.outbox");
    }

    @Test
    void recordsAtTheInclusiveCutoffWithOnlyTheV1Fields() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);

        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();

        assertThat(triggerRecordedAt(MEMBER)).isEqualTo(NOW);
        assertThat(outbox.findPublishable(NOW, 10)).singleElement().satisfies(row -> {
            EventEnvelope envelope = codec.decode(row.envelopeJson());
            assertThat(envelope.eventId()).isNotNull();
            assertThat(envelope.eventType()).isEqualTo("marketing-trigger");
            assertThat(envelope.schemaVersion()).isEqualTo(1);
            assertThat(envelope.producer()).isEqualTo("order");
            assertThat(envelope.aggregateType()).isEqualTo("cart-abandonment");
            assertThat(envelope.aggregateId()).isEqualTo("101");
            assertThat(row.aggregateId()).isEqualTo(envelope.aggregateId());
            assertThat(envelope.occurredAt()).isEqualTo(NOW);
            assertThat(envelope.payload()).isEqualTo(codec.toTree(new ExpectedPayload("ABANDONED_CART", "101", "cart:" + GENERATION, NOW)));
        });
    }

    @Test
    void skipsGuestMissingStateEmptyCartAndNotYetIdle() {
        putCartItem(MEMBER);
        putState(102L, GENERATION, CUTOFF);
        putState(103L, GENERATION, CUTOFF.plusNanos(1_000));
        putCartItem(103L);

        assertThat(processor.recordIfEligible(0L, GENERATION, IDLE_FOR)).isFalse();
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        assertThat(processor.recordIfEligible(102L, GENERATION, IDLE_FOR)).isFalse();
        assertThat(processor.recordIfEligible(103L, GENERATION, IDLE_FOR)).isFalse();

        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
        assertThat(triggerRecordedAt(102L)).isNull();
        assertThat(triggerRecordedAt(103L)).isNull();
    }

    @Test
    void repeatedCallInTheSameTransactionKeepsTheFirstRecord() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();
            assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        });

        assertThat(triggerRecordedAt(MEMBER)).isEqualTo(NOW);
        assertThat(outbox.findPublishable(NOW, 10)).hasSize(1);
    }

    @Test
    void skipsTheRecordedGenerationEvenAfterTheOutboxRowIsPruned() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();

        Long rowId = outbox.findPublishable(NOW, 10).getFirst().id();
        assertThat(outbox.markPublished(rowId, NOW)).isTrue();
        assertThat(outbox.deletePublishedBefore(NOW.plusSeconds(1), 10)).isEqualTo(1);

        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
        assertThat(triggerRecordedAt(MEMBER)).isEqualTo(NOW);
    }

    @Test
    void onlyTheNewGenerationCanBeRecordedAfterReplacement() {
        putState(MEMBER, GENERATION, CUTOFF.minusSeconds(1));
        putCartItem(MEMBER);
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();

        jdbc.update("""
            update orders.cart_abandonment_state set generation = ?, last_activity_at = ?, trigger_recorded_at = null
            where member_id = ?
            """, NEXT_GENERATION, atUtc(CUTOFF), MEMBER);

        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        assertThat(processor.recordIfEligible(MEMBER, NEXT_GENERATION, IDLE_FOR)).isTrue();
        assertThat(processor.recordIfEligible(MEMBER, NEXT_GENERATION, IDLE_FOR)).isFalse();

        List<EventEnvelope> events = outbox.findPublishable(NOW, 10).stream().map(OutboxRow::envelopeJson).map(codec::decode).toList();
        assertThat(events).extracting(event -> event.payload().path("subjectKey").asString())
            .containsExactly("cart:" + GENERATION, "cart:" + NEXT_GENERATION);
        assertThat(events).extracting(EventEnvelope::eventId).doesNotHaveDuplicates();
    }

    @Test
    void rollsBackTheMarkerAndTheAppendedOutboxRowTogether() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();
            entityManager.flush();
            assertThat(triggerRecordedAt(MEMBER)).isEqualTo(NOW);
            assertThat(outbox.findPublishable(NOW, 10)).hasSize(1);
            status.setRollbackOnly();
        });

        assertThat(triggerRecordedAt(MEMBER)).isNull();
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();
        assertThat(outbox.findPublishable(NOW, 10)).hasSize(1);
    }

    @Test
    void concurrentTransactionsRecordTheSameGenerationOnlyOnce() throws Exception {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);

        var firstRecorded = new CountDownLatch(1);
        var commitFirst = new CountDownLatch(1);
        var secondReady = new CountDownLatch(1);
        var secondBackend = new AtomicInteger();
        var transaction = new TransactionTemplate(transactionManager);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> transaction.execute(status -> {
                boolean recorded = processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR);
                firstRecorded.countDown();
                awaitLatch(commitFirst);
                return recorded;
            }));
            try {
                awaitLatch(firstRecorded);
                var second = executor.submit(() -> transaction.execute(status -> {
                    secondBackend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    secondReady.countDown();
                    return processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR);
                }));
                awaitLatch(secondReady);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select cardinality(pg_blocking_pids(?))", Integer.class, secondBackend.get())).isPositive());
                commitFirst.countDown();

                assertThat(first.get(10, TimeUnit.SECONDS)).isTrue();
                assertThat(second.get(10, TimeUnit.SECONDS)).isFalse();
            } finally {
                commitFirst.countDown();
            }
        }

        assertThat(triggerRecordedAt(MEMBER)).isEqualTo(NOW);
        assertThat(outbox.findPublishable(NOW, 10)).hasSize(1);
    }

    private void putState(long memberId, UUID generation, Instant activityAt) {
        jdbc.update("insert into orders.cart_abandonment_state (member_id, generation, last_activity_at) values (?, ?, ?)",
            memberId, generation, atUtc(activityAt));
    }

    private void putCartItem(long memberId) {
        jdbc.update("""
            insert into orders.cart_item (id, created_at, updated_at, custom_option_hash, member_id, quantity, sku_id, version)
            values (?, ?, ?, '', ?, 1, 9001, 0)
            """, memberId, atUtc(CUTOFF), atUtc(CUTOFF), memberId);
    }

    private Instant triggerRecordedAt(long memberId) {
        OffsetDateTime value = jdbc.queryForObject("select trigger_recorded_at from orders.cart_abandonment_state where member_id = ?",
            OffsetDateTime.class, memberId);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime atUtc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }

    private record ExpectedPayload(String scenario, String memberId, String subjectKey, Instant occurredAt) {
    }

    @TestConfiguration
    static class Config {

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        @Bean
        SnowflakeIdGenerator snowflakeIdGenerator() {
            return new SnowflakeIdGenerator(2, 2);
        }

        @Bean
        EventEnvelopeCodec eventEnvelopeCodec() {
            return new EventEnvelopeCodec(65_536);
        }

        @Bean
        EventPublisher eventPublisher(OutboxStore store, EventEnvelopeCodec codec, Clock clock) {
            return new EventPublisher(() -> store, codec, "order", clock);
        }
    }
}
