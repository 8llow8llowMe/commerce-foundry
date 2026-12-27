package com.commercefoundry.domainlayer.cart.adapter.out.persistence;

import static com.commercefoundry.domainlayer.cart.support.CartFixtures.add;
import static com.commercefoundry.domainlayer.cart.support.CartFixtures.catalogSku;
import static com.commercefoundry.domainlayer.cart.support.CartFixtures.onSale;
import static com.commercefoundry.domainlayer.cart.support.CartFixtures.withMaxQuantity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.commercefoundry.domainlayer.cart.adapter.in.internal.presenter.CartAbandonmentEligibilityInternalPresenter;
import com.commercefoundry.domainlayer.cart.adapter.out.event.CartAbandonmentTriggerAdapter;
import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartAbandonmentStateRepository;
import com.commercefoundry.domainlayer.cart.application.command.CartMergeCommand;
import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.cart.application.exception.CartErrorCode;
import com.commercefoundry.domainlayer.cart.application.exception.CartException;
import com.commercefoundry.domainlayer.cart.application.mapper.CartItemMapperImpl;
import com.commercefoundry.domainlayer.cart.application.model.CartMergeSkip;
import com.commercefoundry.domainlayer.cart.application.model.CartMergeSkipReason;
import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentEligibilityInternalUseCase;
import com.commercefoundry.domainlayer.cart.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.domainlayer.cart.application.service.CartAbandonmentEligibilityInternalFacade;
import com.commercefoundry.domainlayer.cart.application.service.CartAbandonmentScanSchedulerFacade;
import com.commercefoundry.domainlayer.cart.application.service.MemberWithdrawnEventFacade;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartProcessor;
import com.commercefoundry.domainlayer.cart.application.service.processor.MemberWithdrawalCartProcessor;
import com.commercefoundry.domainlayer.cart.domain.model.CartAbandonmentCandidate;
import com.commercefoundry.domainlayer.cart.domain.model.CartItem;
import com.commercefoundry.domainlayer.catalog.domain.model.CatalogSku;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.global.messaging.JpaOutboxStore;
import com.commercefoundry.global.messaging.JpaProcessedEventStore;
import com.commercefoundry.global.properties.CartAbandonmentScanProperties;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 실제 장바구니 쓰기와 order outbox 저장소까지만 구동한다. 시험 데이터는 합성 fixture로 준비한다. */
@DataJpaTest
@EnabledWithDockerOrOnCi
@ResourceLock(CartTestPostgres.RESOURCE_LOCK)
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
    CartAbandonmentEligibilityInternalFacade.class,
    CartAbandonmentEligibilityInternalPresenter.class,
    CartAbandonmentProcessor.class,
    CartAbandonmentStoreAdapter.class,
    CartProcessor.class,
    CartItemRepositoryAdapter.class,
    CartItemMapperImpl.class,
    CartAbandonmentTriggerAdapter.class,
    JpaOutboxStore.class,
    MemberWithdrawnEventFacade.class,
    MemberWithdrawalCartProcessor.class,
    JpaProcessedEventStore.class,
    CartAbandonmentPostgresTest.Config.class
})
class CartAbandonmentPostgresTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = CartTestPostgres.instance();

    private static final long MEMBER = 101L;
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final Duration IDLE_FOR = Duration.ofHours(2);
    private static final Instant CUTOFF = NOW.minus(IDLE_FOR);
    private static final Instant ELIGIBLE_FROM = CUTOFF.minusSeconds(3600);
    private static final UUID GENERATION = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID NEXT_GENERATION = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Autowired
    private CartAbandonmentProcessor processor;

    @Autowired
    private CartAbandonmentEligibilityInternalUseCase eligibility;

    @MockitoSpyBean
    private CartAbandonmentTriggerAdapter trigger;

    @Autowired
    private CartAbandonmentStateRepository stateRepository;

    @Autowired
    private CartProcessor cart;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MemberWithdrawnEventUseCase withdrawal;

    @MockitoSpyBean
    private JpaProcessedEventStore processedEvents;

    @Autowired
    private OutboxStore outbox;

    @Autowired
    private EventEnvelopeCodec codec;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @BeforeAll
    static void assertCleanDatabase(@Autowired JdbcTemplate jdbc) {
        CartTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void clearCommittedFixtures(@Autowired JdbcTemplate jdbc) {
        CartTestPostgres.clearCommittedFixtures(jdbc);
        CartTestPostgres.assertEmpty(jdbc);
    }

    @BeforeEach
    void clearFixtures() {
        CartTestPostgres.clearCommittedFixtures(jdbc);
    }

    @Test
    void checksOnlyTheMembersCurrentNonEmptyGeneration() {
        long otherMember = MEMBER + 1;
        putState(MEMBER, GENERATION, NOW);
        putCartItem(MEMBER);
        putState(otherMember, NEXT_GENERATION, NOW);
        putCartItem(otherMember);
        jdbc.update("update orders.cart_abandonment_state set trigger_recorded_at = ? where member_id = ?", atUtc(NOW), MEMBER);

        assertThat(eligibility.check(MEMBER, GENERATION).eligible()).isTrue();
        assertThat(eligibility.check(otherMember, GENERATION).eligible()).isFalse();
        assertThat(eligibility.check(MEMBER, NEXT_GENERATION).eligible()).isFalse();
        assertThat(eligibility.check(MEMBER + 2, GENERATION).eligible()).isFalse();

        cart.changeQuantity(MEMBER, MEMBER, 2, 99);
        UUID rotated = episode().generation();
        assertThat(eligibility.check(MEMBER, GENERATION).eligible()).isFalse();
        assertThat(eligibility.check(MEMBER, rotated).eligible()).isTrue();

        cart.removeItem(MEMBER, MEMBER);
        assertThat(eligibility.check(MEMBER, episode().generation()).eligible()).isFalse();
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void checkoutInvalidationBecomesVisibleOnlyAfterCommit() {
        putCandidate(MEMBER, CUTOFF);
        var checkout = new TransactionTemplate(transactionManager);
        var independentRead = new TransactionTemplate(transactionManager);
        independentRead.setPropagationBehavior(Propagation.REQUIRES_NEW.value());
        independentRead.setReadOnly(true);
        independentRead.setTimeout(3);

        checkout.executeWithoutResult(status -> {
            processor.invalidateForCheckout(MEMBER, GENERATION);
            entityManager.flush();
            boolean visibleBeforeCommit = independentRead.execute(read -> eligibility.check(MEMBER, GENERATION).eligible());
            assertThat(visibleBeforeCommit).isTrue();
        });

        assertThat(eligibility.check(MEMBER, GENERATION).eligible()).isFalse();
        assertThat(cart.getItems(MEMBER)).hasSize(1);
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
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

    @Test
    void actualCartChangesActivateAndRotateTheGenerationWithoutRecordingAnEvent() {
        cart.addItem(MEMBER, add(9001, 1), sku(9001));
        var created = episode();
        assertThat(created.activityAt()).isEqualTo(NOW);
        assertThat(created.recordedAt()).isNull();
        jdbc.update("update orders.cart_abandonment_state set trigger_recorded_at = ? where member_id = ?", atUtc(NOW), MEMBER);
        long itemId = cart.getItems(MEMBER).getFirst().id();

        cart.addItem(MEMBER, add(9001, 1), sku(9001));
        var added = episode();
        assertThat(added.generation()).isNotEqualTo(created.generation());
        assertThat(added.recordedAt()).isNull();
        assertThat(cart.getItem(MEMBER, itemId).quantity()).isEqualTo(2);

        cart.changeQuantity(MEMBER, itemId, 3, 99);
        var changed = episode();
        assertThat(changed.generation()).isNotEqualTo(added.generation());
        assertThat(cart.getItem(MEMBER, itemId).quantity()).isEqualTo(3);

        var merge = new CartMergeCommand(List.of(add(9001, 2), add(9002, 1), add(9003, 1)));
        assertThat(cart.merge(MEMBER, merge, Map.of(9001L, sku(9001), 9002L, sku(9002))))
            .extracting(CartMergeSkip::reason).containsExactly(CartMergeSkipReason.SKU_NOT_FOUND);
        var merged = episode();
        assertThat(merged.generation()).isNotEqualTo(changed.generation());
        assertThat(cart.getItems(MEMBER)).hasSize(2);
        assertThat(cart.getItem(MEMBER, itemId).quantity()).isEqualTo(5);

        cart.removeItem(MEMBER, itemId);
        assertThat(episode().generation()).isNotEqualTo(merged.generation());
        assertThat(cart.getItems(MEMBER)).singleElement().extracting(CartItem::skuId).isEqualTo(9002L);
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void noOpsLeaveLegacyCartUntrackedAndPreserveAnExistingRecordedGeneration() {
        putCartItem(MEMBER);
        var cappedSku = catalogSku(withMaxQuantity(onSale(9001, 10_000), 1));
        var capped = new CartMergeCommand(List.of(add(9001, 1)));
        var missing = new CartMergeCommand(List.of(add(9002, 1)));

        cart.changeQuantity(MEMBER, MEMBER, 1, 99);
        assertThat(cart.merge(MEMBER, capped, Map.of(9001L, cappedSku))).isEmpty();
        assertThat(cart.merge(MEMBER, missing, Map.of()))
            .extracting(CartMergeSkip::reason).containsExactly(CartMergeSkipReason.SKU_NOT_FOUND);
        assertThat(stateCount(MEMBER)).isZero();
        assertThat(cart.getItem(MEMBER, MEMBER).quantity()).isOne();

        putState(MEMBER, GENERATION, CUTOFF);
        jdbc.update("update orders.cart_abandonment_state set trigger_recorded_at = ? where member_id = ?", atUtc(NOW), MEMBER);
        var recorded = episode();
        cart.changeQuantity(MEMBER, MEMBER, 1, 99);
        assertThat(cart.merge(MEMBER, capped, Map.of(9001L, cappedSku))).isEmpty();
        assertThat(episode()).isEqualTo(recorded);
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void lastPhysicalDeleteKeepsLockRowAndInvalidatesOldGeneration() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);

        cart.removeItem(MEMBER, MEMBER);
        var emptied = episode();
        assertThat(emptied.generation()).isNotEqualTo(GENERATION);
        assertThat(emptied.activityAt()).isEqualTo(NOW);
        assertThat(cart.getItems(MEMBER)).isEmpty();
        assertThat(stateCount(MEMBER)).isOne();
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();

        jdbc.update("update orders.cart_abandonment_state set last_activity_at = ? where member_id = ?", atUtc(CUTOFF), MEMBER);
        assertThat(processor.recordIfEligible(MEMBER, emptied.generation(), IDLE_FOR)).isFalse();
        cart.addItem(MEMBER, add(9001, 1), sku(9001));
        assertThat(episode().generation()).isNotEqualTo(emptied.generation());
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void validationAndOwnershipFailuresDoNotCommitProvisionalRows() {
        putCartItem(MEMBER);
        assertThatThrownBy(() -> cart.changeQuantity(MEMBER, MEMBER, 6, 5)).isInstanceOfSatisfying(CartException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(CartErrorCode.CART_QUANTITY_EXCEEDED));
        long other = MEMBER + 1;
        assertThatThrownBy(() -> cart.removeItem(other, MEMBER)).isInstanceOfSatisfying(CartException.class,
            failure -> assertThat(failure.getErrorCode()).isEqualTo(CartErrorCode.CART_ITEM_NOT_FOUND));
        assertThat(stateCount(MEMBER)).isZero();
        assertThat(stateCount(other)).isZero();
        assertThat(cart.getItem(MEMBER, MEMBER).quantity()).isOne();
    }

    @Test
    void rollbackRevertsTheCartAndGenerationTogether() {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            cart.addItem(MEMBER, add(9001, 1), sku(9001));
            entityManager.flush();
            assertThat(stateCount(MEMBER)).isOne();
            status.setRollbackOnly();
        });
        assertThat(cart.getItems(MEMBER)).isEmpty();
        assertThat(stateCount(MEMBER)).isZero();

        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);
        transaction.executeWithoutResult(status -> {
            cart.changeQuantity(MEMBER, MEMBER, 2, 99);
            entityManager.flush();
            assertThat(episode().generation()).isNotEqualTo(GENERATION);
            assertThat(cart.getItem(MEMBER, MEMBER).quantity()).isEqualTo(2);
            status.setRollbackOnly();
        });
        assertThat(episode()).isEqualTo(new Episode(GENERATION, CUTOFF, null));
        assertThat(cart.getItem(MEMBER, MEMBER).quantity()).isOne();
    }

    @Test
    void realConcurrentFirstAddsSerializeOnTheNewStateRow() throws Exception {
        var firstWritten = new CountDownLatch(1);
        var commitFirst = new CountDownLatch(1);
        var secondReady = new CountDownLatch(1);
        var secondBackend = new AtomicInteger();
        var transaction = new TransactionTemplate(transactionManager);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> transaction.execute(status -> {
                cart.addItem(MEMBER, add(9001, 1), sku(9001));
                entityManager.flush();
                var initialGeneration = episode().generation();
                firstWritten.countDown();
                awaitLatch(commitFirst);
                return initialGeneration;
            }));
            try {
                awaitLatch(firstWritten);
                var second = executor.submit(() -> transaction.executeWithoutResult(status -> {
                    secondBackend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    secondReady.countDown();
                    cart.addItem(MEMBER, add(9001, 1), sku(9001));
                }));
                awaitLatch(secondReady);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select cardinality(pg_blocking_pids(?))", Integer.class, secondBackend.get())).isPositive());
                commitFirst.countDown();

                var initial = first.get(10, TimeUnit.SECONDS);
                second.get(10, TimeUnit.SECONDS);
                assertThat(episode().generation()).isNotEqualTo(initial);
            } finally {
                commitFirst.countDown();
            }
        }

        assertThat(cart.getItems(MEMBER)).singleElement().extracting(CartItem::quantity).isEqualTo(2);
        assertThat(stateCount(MEMBER)).isOne();
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void candidateWaitingForCartChangeRejectsTheOldGeneration() throws Exception {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);
        var item = cart.getItems(MEMBER).getFirst();
        var cartChanged = new CountDownLatch(1);
        var commitCart = new CountDownLatch(1);
        var candidateReady = new CountDownLatch(1);
        var candidateBackend = new AtomicInteger();
        var transaction = new TransactionTemplate(transactionManager);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = executor.submit(() -> transaction.executeWithoutResult(status -> {
                cart.changeQuantity(MEMBER, item.id(), item.quantity() + 1, 99);
                entityManager.flush();
                cartChanged.countDown();
                awaitLatch(commitCart);
            }));
            try {
                awaitLatch(cartChanged);
                var candidate = executor.submit(() -> transaction.execute(status -> {
                    candidateBackend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    candidateReady.countDown();
                    return processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR);
                }));
                awaitLatch(candidateReady);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select cardinality(pg_blocking_pids(?))", Integer.class, candidateBackend.get())).isPositive());
                commitCart.countDown();

                writer.get(10, TimeUnit.SECONDS);
                assertThat(candidate.get(10, TimeUnit.SECONDS)).isFalse();
            } finally {
                commitCart.countDown();
            }
        }

        assertThat(episode().generation()).isNotEqualTo(GENERATION);
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void checkoutInvalidationSurvivesNoOpButActualCartMutationStartsAnEligibleEpisode() {
        putState(MEMBER, GENERATION, CUTOFF);
        putCartItem(MEMBER);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> processor.invalidateForCheckout(MEMBER, GENERATION));

        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        cart.changeQuantity(MEMBER, MEMBER, 1, 99);
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();

        cart.changeQuantity(MEMBER, MEMBER, 2, 99);
        UUID next = episode().generation();
        assertThat(next).isNotEqualTo(GENERATION);
        jdbc.update("update orders.cart_abandonment_state set last_activity_at = ? where member_id = ?", atUtc(CUTOFF), MEMBER);
        assertThat(processor.recordIfEligible(MEMBER, next, IDLE_FOR)).isTrue();
    }

    @Test
    void duePagesUseTheActivityAndMemberKeyAndExcludeIneligibleRows() {
        putCandidate(109, CUTOFF);
        putCandidate(108, CUTOFF);
        putCandidate(107, CUTOFF.minusSeconds(1));
        putCandidate(106, ELIGIBLE_FROM);
        putCandidate(105, ELIGIBLE_FROM.minusSeconds(1));
        putCandidate(104, CUTOFF.plusNanos(1_000));
        putCandidate(103, CUTOFF.minusSeconds(2));
        putCandidate(102, CUTOFF.minusSeconds(3));
        putState(101, GENERATION, ELIGIBLE_FROM.plusSeconds(1));
        jdbc.update("update orders.cart_abandonment_state set trigger_recorded_at = last_activity_at where member_id = 103");
        jdbc.update("update orders.cart_abandonment_state set checkout_invalidated_at = last_activity_at where member_id = 102");

        var page = processor.findDue(ELIGIBLE_FROM, CUTOFF, ELIGIBLE_FROM, 0, 2);
        assertThat(page).extracting(CartAbandonmentCandidate::memberId).containsExactly(107L, 108L);
        var last = page.getLast();
        assertThat(processor.findDue(ELIGIBLE_FROM, CUTOFF, last.lastActivityAt(), last.memberId(), 2))
            .extracting(CartAbandonmentCandidate::memberId).containsExactly(109L);
    }

    @Test
    void busyAndFailingCandidatesDoNotBlockLaterPagesOrRestart() throws Exception {
        putCandidate(101, ELIGIBLE_FROM.plusSeconds(1));
        putCandidate(102, ELIGIBLE_FROM.plusSeconds(2));
        putCandidate(103, ELIGIBLE_FROM.plusSeconds(3));
        doThrow(new IllegalStateException("synthetic outbox failure")).when(trigger).enqueue(101, GENERATION, NOW);
        var scanner = scanner(2);
        var transaction = new TransactionTemplate(transactionManager);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var cartWriter = executor.submit(() -> transaction.executeWithoutResult(status -> {
                assertThat(stateRepository.lockActiveGeneration(102, GENERATION)).isPresent();
                locked.countDown();
                awaitLatch(release);
            }));
            try {
                awaitLatch(locked);
                // The writer still holds its row. The scanner must finish this tick and then reach the next page.
                var scan = executor.submit(() -> {
                    scanner.scanOnePage();
                    scanner.scanOnePage();
                });
                scan.get(5, TimeUnit.SECONDS);
                assertThat(outbox.findPublishable(NOW, 10)).extracting(OutboxRow::aggregateId).containsExactly("103");
            } finally {
                release.countDown();
            }
            cartWriter.get(10, TimeUnit.SECONDS);
        }

        var restarted = scanner(2);
        restarted.scanOnePage();
        restarted.scanOnePage();
        assertThat(outbox.findPublishable(NOW, 10)).extracting(OutboxRow::aggregateId).containsExactly("103", "102");
        assertThat(triggerRecordedAt(101)).isNull();
    }

    @Test
    void overlappingScannersRecordOnlyOnceWithAnUncommittedMarker() throws Exception {
        putCandidate(MEMBER, CUTOFF);
        var recording = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            recording.countDown();
            awaitLatch(release);
            return null;
        }).when(trigger).enqueue(MEMBER, GENERATION, NOW);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(scanner(1)::scanOnePage);
            try {
                awaitLatch(recording);
                // The second replica sees the old committed state but cannot lock the row.
                executor.submit(scanner(1)::scanOnePage).get(2, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            first.get(10, TimeUnit.SECONDS);
        }

        assertThat(outbox.findPublishable(NOW, 10)).singleElement().extracting(OutboxRow::aggregateId).isEqualTo("101");
    }

    @Test
    void scannedGenerationIsRecheckedAfterMutationCheckoutAndClockRollback() {
        putCandidate(101, CUTOFF);
        putCandidate(102, CUTOFF);
        putCandidate(103, CUTOFF.plusNanos(1_000));
        Instant laterRoundCutoff = CUTOFF.plusSeconds(1);
        var page = processor.findDue(ELIGIBLE_FROM, laterRoundCutoff, ELIGIBLE_FROM, 0, 3);
        assertThat(page).hasSize(3);
        cart.changeQuantity(101, 101, 2, 99);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> processor.invalidateForCheckout(102, GENERATION));

        for (var candidate : page) {
            assertThat(processor.recordScannedCandidate(candidate, ELIGIBLE_FROM, laterRoundCutoff, IDLE_FOR)).isFalse();
        }
        assertThat(outbox.findPublishable(NOW, 10)).isEmpty();
    }

    @Test
    void postgresqlUsesDueIndexForTheBoundedKeysetWithSelectiveMarkers() {
        jdbc.update("""
            insert into orders.cart_abandonment_state (member_id, generation, last_activity_at, trigger_recorded_at, checkout_invalidated_at)
            select id, ?, ?, case when id % 2 = 0 then ? end, case when id % 2 = 1 then ? end
            from generate_series(1000, 10000) id
            """, GENERATION, atUtc(CUTOFF), atUtc(CUTOFF), atUtc(CUTOFF));
        jdbc.update("""
            insert into orders.cart_item (id, created_at, updated_at, custom_option_hash, member_id, quantity, sku_id, version)
            select id, ?, ?, '', id, 1, 9001, 0 from generate_series(1000, 10000) id
            """, atUtc(CUTOFF), atUtc(CUTOFF));
        putCandidate(101, CUTOFF);
        putCandidate(102, CUTOFF);
        putCandidate(103, CUTOFF);
        jdbc.execute("analyze orders.cart_abandonment_state");
        jdbc.execute("analyze orders.cart_item");

        // Same predicates/order/limit as the HQL tuple query. Run on the default PostgreSQL planner.
        List<String> plan = jdbc.queryForList("""
            explain (analyze, buffers)
            select state.member_id, state.generation, state.last_activity_at
            from orders.cart_abandonment_state state
            where state.trigger_recorded_at is null and state.checkout_invalidated_at is null
              and state.last_activity_at > ? and state.last_activity_at <= ?
              and (state.last_activity_at, state.member_id) > (?, ?)
              and exists (select item.id from orders.cart_item item where item.member_id = state.member_id)
            order by state.last_activity_at, state.member_id
            fetch first ? rows only
            """, String.class, atUtc(ELIGIBLE_FROM), atUtc(CUTOFF), atUtc(CUTOFF), 101L, 1);
        assertThat(plan).anySatisfy(row -> assertThat(row).contains("idx_cart_abandonment_state_trigger_checkout_activity_member"));
        assertThat(processor.findDue(ELIGIBLE_FROM, CUTOFF, CUTOFF, 101, 1))
            .extracting(CartAbandonmentCandidate::memberId).containsExactly(102L);
    }

    /** 이미 outbox 에 쌓인 이탈 알림도 발송 직전 회차 확인(operations → order)에서 걸린다. */
    @Test
    void withdrawalDeletesOnlyThatMembersCartAndStopsItsAbandonmentNotice() {
        long otherMember = MEMBER + 1;
        putCandidate(MEMBER, CUTOFF);
        putCandidate(otherMember, CUTOFF);
        putCustomOption(MEMBER);
        putCustomOption(otherMember);
        putOrderRequest(MEMBER);
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isTrue();

        withdrawal.clearCart(new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER));

        assertThat(cartRows(MEMBER)).isZero();
        assertThat(stateCount(MEMBER)).isZero();
        assertThat(eligibility.check(MEMBER, GENERATION).eligible()).isFalse();
        assertThat(processor.recordIfEligible(MEMBER, GENERATION, IDLE_FOR)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from orders.order_request where member_id = ?", Integer.class, MEMBER)).isOne();
        assertThat(cartRows(otherMember)).isEqualTo(2);
        assertThat(eligibility.check(otherMember, GENERATION).eligible()).isTrue();
    }

    @Test
    void withdrawalWithoutCartAndRedeliverySucceedWithOneProcessedRecord() {
        var event = new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER);

        withdrawal.clearCart(event);
        withdrawal.clearCart(event);

        assertThat(stateCount(MEMBER)).isZero();
        assertThat(jdbc.queryForList("select consumer_group || ' ' || event_type from orders.processed_event where event_id = ?", String.class,
            event.eventId())).containsExactly("commerce-foundry.test.order.member-withdrawn member-withdrawn");
    }

    @Test
    void failedWithdrawalKeepsTheCartAndSucceedsOnRetry() {
        var event = new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER);
        putCandidate(MEMBER, CUTOFF);
        putCustomOption(MEMBER);
        doThrow(new IllegalStateException("record failed")).doCallRealMethod()
            .when(AopTestUtils.<JpaProcessedEventStore>getTargetObject(processedEvents)).record(any(), any(), any(), any());

        assertThatThrownBy(() -> withdrawal.clearCart(event)).hasMessage("record failed");
        assertThat(cartRows(MEMBER)).isEqualTo(2);
        assertThat(eligibility.check(MEMBER, GENERATION).eligible()).isTrue();

        withdrawal.clearCart(event);
        assertThat(cartRows(MEMBER)).isZero();
        assertThat(stateCount(MEMBER)).isZero();
    }

    /** 첫 담기라 회차 행이 아직 커밋되지 않았어도 기다렸다가 그 줄까지 지운다. */
    @Test
    void withdrawalWaitsForAnInFlightFirstAddAndDeletesItToo() throws Exception {
        var added = new CountDownLatch(1);
        var commitAdd = new CountDownLatch(1);
        var ready = new CountDownLatch(1);
        var backend = new AtomicInteger();
        var transaction = new TransactionTemplate(transactionManager);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var add = executor.submit(() -> transaction.executeWithoutResult(status -> {
                cart.addItem(MEMBER, add(9001, 1), sku(9001));
                entityManager.flush();
                added.countDown();
                awaitLatch(commitAdd);
            }));
            try {
                awaitLatch(added);
                var clear = executor.submit(() -> transaction.executeWithoutResult(status -> {
                    backend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    ready.countDown();
                    withdrawal.clearCart(new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER));
                }));
                awaitLatch(ready);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select cardinality(pg_blocking_pids(?))", Integer.class, backend.get())).isPositive());
                commitAdd.countDown();
                add.get(10, TimeUnit.SECONDS);
                clear.get(10, TimeUnit.SECONDS);
            } finally {
                commitAdd.countDown();
            }
        }

        assertThat(cartRows(MEMBER)).isZero();
        assertThat(stateCount(MEMBER)).isZero();
    }

    /** 정리가 지울 회차 행을 기다리던 담기는 500 이 아니라 409 로 끝나고 줄을 남기지 않는다. */
    @Test
    void addWaitingOnTheStateRowDeletedByWithdrawalIsAConflict() throws Exception {
        var locked = new CountDownLatch(1);
        var commitClear = new CountDownLatch(1);
        var ready = new CountDownLatch(1);
        var backend = new AtomicInteger();
        var transaction = new TransactionTemplate(transactionManager);
        putCandidate(MEMBER, CUTOFF);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var clear = executor.submit(() -> transaction.executeWithoutResult(status -> {
                stateRepository.lockByMemberId(MEMBER).orElseThrow();
                locked.countDown();
                awaitLatch(commitClear);
                withdrawal.clearCart(new MemberWithdrawnCommand(UUID.randomUUID(), MEMBER));
            }));
            try {
                awaitLatch(locked);
                var add = executor.submit(() -> transaction.executeWithoutResult(status -> {
                    backend.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                    ready.countDown();
                    cart.addItem(MEMBER, add(9001, 1), sku(9001));
                }));
                awaitLatch(ready);
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                    "select cardinality(pg_blocking_pids(?))", Integer.class, backend.get())).isPositive());
                commitClear.countDown();
                clear.get(10, TimeUnit.SECONDS);
                assertThatThrownBy(() -> add.get(10, TimeUnit.SECONDS)).cause().isInstanceOfSatisfying(CartException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(CartErrorCode.CART_CONCURRENTLY_MODIFIED));
            } finally {
                commitClear.countDown();
            }
        }

        assertThat(cartRows(MEMBER)).isZero();
        assertThat(stateCount(MEMBER)).isZero();
    }

    /** 장바구니 줄과 맞춤 제작 입력 행의 합. {@link #putCartItem} 은 줄 아이디를 회원 아이디로 쓴다. */
    private int cartRows(long memberId) {
        return jdbc.queryForObject("""
            select (select count(*) from orders.cart_item where member_id = ?)
                + (select count(*) from orders.cart_item_custom_option where cart_item_id = ?)
            """, Integer.class, memberId, memberId);
    }

    private void putCustomOption(long memberId) {
        jdbc.update("""
            insert into orders.cart_item_custom_option (id, created_at, updated_at, cart_item_id, display_order, field_key, field_value)
            values (?, ?, ?, ?, 0, 'chest', '90')
            """, memberId, atUtc(CUTOFF), atUtc(CUTOFF), memberId);
    }

    private void putOrderRequest(long memberId) {
        jdbc.update("""
            insert into orders.order_request (id, created_at, updated_at, idempotency_key, lease_expires_at, member_id, order_id, request_hash, status, version)
            values (?, ?, ?, ?, ?, ?, 7001, ?, 'COMPLETED', 0)
            """, memberId, atUtc(CUTOFF), atUtc(CUTOFF), UUID.randomUUID(), atUtc(CUTOFF), memberId, "a".repeat(64));
    }

    private CartAbandonmentScanSchedulerFacade scanner(int pageSize) {
        var properties = new CartAbandonmentScanProperties(ELIGIBLE_FROM, IDLE_FOR, Duration.ofMinutes(1), pageSize);
        return new CartAbandonmentScanSchedulerFacade(processor, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void putCandidate(long memberId, Instant activityAt) {
        putState(memberId, GENERATION, activityAt);
        putCartItem(memberId);
    }

    private Episode episode() {
        return jdbc.queryForObject("""
            select generation, last_activity_at, trigger_recorded_at
            from orders.cart_abandonment_state where member_id = ?
            """, (rs, row) -> {
                var recordedAt = rs.getObject("trigger_recorded_at", OffsetDateTime.class);
                return new Episode(rs.getObject("generation", UUID.class),
                    rs.getObject("last_activity_at", OffsetDateTime.class).toInstant(), recordedAt == null ? null : recordedAt.toInstant());
            }, MEMBER);
    }

    private int stateCount(long memberId) {
        return jdbc.queryForObject("select count(*) from orders.cart_abandonment_state where member_id = ?", Integer.class, memberId);
    }

    private static CatalogSku sku(long skuId) {
        return catalogSku(onSale(skuId, 10_000));
    }

    private record Episode(UUID generation, Instant activityAt, Instant recordedAt) {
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
        TopicNames topicNames() {
            return new TopicNames("commerce-foundry.test", "order");
        }

        @Bean
        EventPublisher eventPublisher(OutboxStore store, EventEnvelopeCodec codec, Clock clock) {
            return new EventPublisher(() -> store, codec, "order", clock);
        }
    }
}
