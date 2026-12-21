package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.cart.adapter.out.persistence.CartAbandonmentStoreAdapter;
import com.commercefoundry.domainlayer.cart.adapter.out.persistence.repository.CartAbandonmentStateRepository;
import com.commercefoundry.domainlayer.cart.application.port.out.CartAbandonmentTriggerPort;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.domainlayer.catalog.application.service.processor.CatalogSkuProcessor;
import com.commercefoundry.domainlayer.order.adapter.in.web.presenter.OrderWebPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.exception.OrderSaveException;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapperImpl;
import com.commercefoundry.domainlayer.order.application.mapper.OrderRequestMapperImpl;
import com.commercefoundry.domainlayer.order.support.OrderCreatePersistenceContract;
import com.commercefoundry.domainlayer.order.application.port.out.OrderRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.OrderCheckoutCommitFacade;
import com.commercefoundry.domainlayer.order.application.service.OrderWebFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderQuoteProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderStockProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderQuote;
import com.commercefoundry.domainlayer.order.domain.model.OrderRequest;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatusHistory;
import com.commercefoundry.domainlayer.order.support.OrderFixtures;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.global.properties.OrderProperties;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.persistence.config.SnowflakeConfigurer;
import com.commercefoundry.persistence.config.SnowflakePropertiesConfig;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@ResourceLock(OrderRequestConfirmationTestPostgres.RESOURCE_LOCK)
@Execution(ExecutionMode.SAME_THREAD)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=orders",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "snowflake.datacenter-id=1", "snowflake.worker-id=2"})
@Import({QuerydslConfigurer.class, OrderServiceFeaturesConfig.class, SnowflakePropertiesConfig.class, SnowflakeConfigurer.class, OrderRepositoryAdapter.class,
    OrderRequestRepositoryAdapter.class, OrderMapperImpl.class, OrderRequestMapperImpl.class, OrderProcessor.class,
    OrderCheckoutCommitFacade.class, CartAbandonmentProcessor.class, CartAbandonmentStoreAdapter.class, OrderRequestPersistenceTest.Properties.class})
class OrderRequestPersistenceTest extends OrderCreatePersistenceContract {
    @MockitoBean CartAbandonmentTriggerPort outbox;
    @Autowired CartAbandonmentProcessor abandonment;
    @Autowired CartAbandonmentStoreAdapter cartStore;
    @Autowired CartAbandonmentStateRepository cartStates;
    @Autowired OrderProcessor orderProcessor;
    @Autowired JdbcTemplate jdbc;

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = OrderRequestConfirmationTestPostgres.instance();

    @BeforeAll
    static void assertCleanDatabase(@Autowired JdbcTemplate jdbc) {
        OrderRequestConfirmationTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void cleanCommittedFixtures(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        OrderRequestConfirmationTestPostgres.cleanCommittedFixtures(jdbc, transactionManager);
    }

    @Override protected boolean postgres() { return true; }

    @Test
    void successfulOrderInvalidatesItsCapturedGenerationWithoutChangingCartOrOutboxMarker() {
        var request = owned();
        long memberId = request.memberId();
        Instant recordedAt = NOW.minusSeconds(30);
        UUID generation = seedCart(memberId, recordedAt);

        assertThat(abandonment.findActiveGeneration(memberId)).contains(generation);
        commit(request, generation);

        var state = cartStates.findById(memberId).orElseThrow();
        assertThat(state.getGeneration()).isEqualTo(generation);
        assertThat(state.getCheckoutInvalidatedAt()).isEqualTo(NOW);
        assertThat(state.getTriggerRecordedAt()).isEqualTo(recordedAt);
        assertThat(jdbc.queryForObject("select count(*) from orders.cart_item where member_id = ?", Integer.class, memberId)).isOne();
        assertThat(abandonment.findActiveGeneration(memberId)).isEmpty();
        verifyNoInteractions(outbox);
    }

    @Test
    void replayDoesNotInvalidateAYoungerGeneration() {
        var request = owned();
        UUID generation = seedCart(request.memberId(), null);
        commit(request, generation);
        UUID newGeneration = tx().execute(status -> {
            cartStore.lockForMutation(request.memberId());
            cartStore.rotateGeneration(request.memberId());
            return cartStates.findById(request.memberId()).orElseThrow().getGeneration();
        });
        var catalog = mock(CatalogSkuProcessor.class);
        var stock = mock(OrderStockProcessor.class);
        var facade = new OrderWebFacade(catalog, mock(OrderQuoteProcessor.class), processor(NOW), stock, orderProcessor, abandonment,
            orderCheckoutCommitFacade, mock(OrderWebPresenter.class));

        assertThat(facade.create(request.memberId(), request.idempotencyKey(), command()).created()).isFalse();

        assertThat(newGeneration).isNotEqualTo(generation);
        assertThat(abandonment.findActiveGeneration(request.memberId())).contains(newGeneration);
        verifyNoInteractions(catalog, stock, outbox);
    }

    @Test
    void postInsertFailureRollsBackCartMarkerTogetherWithOrderAndRequest() {
        var request = owned();
        UUID generation = seedCart(request.memberId(), null);
        doAnswer(call -> {
            call.callRealMethod();
            assertThat(cartStates.findById(request.memberId()).orElseThrow().getCheckoutInvalidatedAt()).isEqualTo(NOW);
            throw new OrderSaveException(OrderSaveException.Reason.REJECTED, "SimulatedFailure");
        }).when(AopTestUtils.<OrderRepositoryPort>getUltimateTargetObject(orderStorage)).insert(any(), any());

        assertThatThrownBy(() -> commit(request, generation))
            .isInstanceOfSatisfying(OrderException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(OrderErrorCode.ORDER_SAVE_FAILED));

        assertNotCommitted(request, generation);
    }

    @Test
    void existingOrderPrimaryKeyRollsBackProvisionalInvalidation() {
        var request = owned();
        UUID generation = seedCart(request.memberId(), null);
        var reservation = reservation(request);
        Order existing = Order.place(request.orderId(), request.memberId(), quote(), this::id, command().shippingAddress(),
            reservation.reservationId(), reservation.expiresAt());
        tx().executeWithoutResult(status -> orders.insert(existing, OrderStatusHistory.created(id(), existing)));

        assertThatThrownBy(() -> commit(request, generation))
            .isInstanceOfSatisfying(OrderSaveException.class, ex -> assertThat(ex.getReason()).isEqualTo(OrderSaveException.Reason.ALREADY_SAVED));

        assertThat(orders.findByIdAndMemberId(request.orderId(), request.memberId())).isPresent();
        assertThat(requests.findByMemberIdAndIdempotencyKey(request.memberId(), request.idempotencyKey()).orElseThrow().status())
            .isEqualTo(OrderRequest.Status.PROCESSING);
        assertThat(abandonment.findActiveGeneration(request.memberId())).contains(generation);
    }

    @Test
    void checkoutWaitingForCartWriterPreservesGenerationRotatedAtTheSameTime() throws Exception {
        var request = owned();
        UUID oldGeneration = seedCart(request.memberId(), null);
        jdbc.update("update orders.cart_abandonment_state set last_activity_at = ? where member_id = ?", atUtc(NOW), request.memberId());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var lockHeld = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var blockerPid = new AtomicInteger();
            var cartWrite = pool.submit(() -> tx().executeWithoutResult(status -> {
                cartStore.lockForMutation(request.memberId());
                blockerPid.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                lockHeld.countDown();
                awaitSignal(release);
                cartStore.rotateGeneration(request.memberId());
            }));
            try {
                awaitSignal(lockHeld);
                assertThat(abandonment.findActiveGeneration(request.memberId())).contains(oldGeneration);
                var checkout = pool.submit(() -> commit(request, oldGeneration));
                awaitCheckoutWaitingFor(blockerPid.get());
                release.countDown();
                cartWrite.get(6, TimeUnit.SECONDS);
                assertThat(checkout.get(6, TimeUnit.SECONDS).id()).isEqualTo(request.orderId());
            } finally {
                release.countDown();
            }
        }
        var changed = cartStates.findById(request.memberId()).orElseThrow();
        assertThat(changed.getGeneration()).isNotEqualTo(oldGeneration);
        assertThat(changed.getLastActivityAt()).isEqualTo(NOW);
        assertThat(changed.getCheckoutInvalidatedAt()).isNull();
    }

    @Test
    void reservationAndLeaseAreCheckedAfterWaitingForTheCartLock() throws Exception {
        assertExpiredAfterWaiting(true);
        assertExpiredAfterWaiting(false);
    }

    private void assertExpiredAfterWaiting(boolean reservationExpires) throws Exception {
        when(clock.instant()).thenReturn(NOW);
        var request = owned();
        UUID generation = seedCart(request.memberId(), null);
        var reservation = reservation(request);
        Instant clockAfterWait = reservationExpires ? reservation.expiresAt() : request.leaseExpiresAt().minusSeconds(5);
        var expectedError = reservationExpires ? OrderErrorCode.PRODUCT_SERVICE_UNAVAILABLE : OrderErrorCode.IDEMPOTENCY_IN_PROGRESS;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var lockHeld = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var blockerPid = new AtomicInteger();
            var blocker = pool.submit(() -> tx().executeWithoutResult(status -> {
                cartStore.lockForMutation(request.memberId());
                blockerPid.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
                lockHeld.countDown();
                awaitSignal(release);
            }));
            try {
                awaitSignal(lockHeld);
                var checkout = pool.submit(() -> orderCheckoutCommitFacade.commit(
                    request.memberId(), request, command(), quote(), reservation, Optional.of(generation)));
                awaitCheckoutWaitingFor(blockerPid.get());
                when(clock.instant()).thenReturn(clockAfterWait);
                release.countDown();
                blocker.get(6, TimeUnit.SECONDS);
                assertThatThrownBy(() -> checkout.get(6, TimeUnit.SECONDS)).cause()
                    .isInstanceOfSatisfying(OrderException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(expectedError));
            } finally {
                release.countDown();
            }
        }
        assertNotCommitted(request, generation);
    }

    private void awaitCheckoutWaitingFor(int blockerPid) {
        await().atMost(Duration.ofSeconds(3)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
            select exists (
                select from pg_stat_activity
                where datname = current_database() and ? = any(pg_blocking_pids(pid))
            )
            """, Boolean.class, blockerPid)));
    }

    private static void awaitSignal(CountDownLatch latch) {
        try {
            if (!latch.await(6, TimeUnit.SECONDS)) {
                throw new AssertionError("database lock test timed out");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    private UUID seedCart(long memberId, Instant recordedAt) {
        UUID generation = UUID.randomUUID();
        jdbc.update("""
            insert into orders.cart_item (id, created_at, updated_at, custom_option_hash, member_id, quantity, sku_id, version)
            values (?, ?, ?, '', ?, 1, 101, 0)
            """, id(), atUtc(NOW), atUtc(NOW), memberId);
        jdbc.update("""
            insert into orders.cart_abandonment_state (member_id, generation, last_activity_at, trigger_recorded_at)
            values (?, ?, ?, ?)
            """, memberId, generation, atUtc(NOW.minusSeconds(60)), recordedAt == null ? null : atUtc(recordedAt));
        return generation;
    }

    private static OffsetDateTime atUtc(Instant now) {
        return now.atOffset(ZoneOffset.UTC);
    }

    private OrderQuote quote() {
        return OrderFixtures.domesticQuote(OrderFixtures.quoteLine(101, 1000, 1));
    }

    private Order commit(OrderRequest request, UUID generation) {
        return orderCheckoutCommitFacade.commit(request.memberId(), request, command(), quote(), reservation(request), Optional.of(generation));
    }

    private void assertNotCommitted(OrderRequest request, UUID generation) {
        assertThat(orders.findByIdAndMemberId(request.orderId(), request.memberId())).isEmpty();
        assertThat(requests.findByMemberIdAndIdempotencyKey(request.memberId(), request.idempotencyKey()).orElseThrow().status())
            .isEqualTo(OrderRequest.Status.PROCESSING);
        assertThat(abandonment.findActiveGeneration(request.memberId())).contains(generation);
    }

    /** 주문 처리기의 수량 창(#436)이 쓰는 설정 — 기본값으로 묶는다. */
    @TestConfiguration
    @EnableConfigurationProperties(OrderProperties.class)
    static class Properties {
    }
}
