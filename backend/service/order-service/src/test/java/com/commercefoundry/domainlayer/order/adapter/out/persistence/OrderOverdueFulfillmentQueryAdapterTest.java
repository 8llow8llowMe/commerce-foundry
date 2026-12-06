package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.OrderEntity;
import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.info.OrderOverdueFulfillmentInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.mapper.ClaimMapper;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapperImpl;
import com.commercefoundry.domainlayer.order.application.mapper.OrderPaymentMapperImpl;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderOverdueFulfillmentProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.test.context.transaction.TestTransaction;

@DataJpaTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:overdue-fulfillment;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS orders",
    "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Sql(statements = {"delete from orders.claim_item", "delete from orders.claim", "delete from orders.order_payment", "delete from orders.orders"},
    executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD, config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, OrderOverdueFulfillmentQueryAdapter.class,
    OrderOverdueFulfillmentProcessor.class, ClaimRepositoryAdapter.class, ClaimMapper.class, OrderOverdueFulfillmentQueryAdapterTest.FixedClock.class})
class OrderOverdueFulfillmentQueryAdapterTest {

    private static final Instant FROM = Instant.parse("2026-11-27T00:00:00Z");
    private static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00Z");
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant BEFORE_CUTOFF = CUTOFF.minus(1, ChronoUnit.MICROS);

    @Autowired private TestEntityManager entityManager;
    @Autowired private OrderOverdueFulfillmentUseCase useCase;
    @Autowired private ClaimRepositoryPort claims;

    private final AtomicLong ids = new AtomicLong(1000);
    private final OrderMapperImpl orders = new OrderMapperImpl();
    private final OrderPaymentMapperImpl payments = new OrderPaymentMapperImpl();

    @Test
    void filtersOnStoredApprovalFromInclusiveAndCutoffExclusive() {
        persistPaid(order(11, OrderStatus.PREPARING, null), FROM.minus(1, ChronoUnit.MICROS));
        persistPaid(order(12, OrderStatus.PREPARING, null), CUTOFF);
        persistPaid(order(13, OrderStatus.PREPARING, null), CUTOFF.plus(1, ChronoUnit.MICROS));
        persistPaid(order(14, OrderStatus.PREPARING, null), BEFORE_CUTOFF);
        persistPaid(order(15, OrderStatus.PREPARING, null), FROM);
        commitFixturesAndResetStatistics();

        var result = useCase.read(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 5));

        assertThat(result.candidates()).containsExactly(new Candidate(15, FROM), new Candidate(14, BEFORE_CUTOFF));
        assertThat(result.truncated()).isFalse();
        assertThat(result.missingApprovalEvidence()).isFalse();
    }

    @Test
    void excludesShippedOrdersAndCancellationHoldsEvenWithAnOldApproval() {
        persistPaid(order(21, OrderStatus.CANCEL_REQUESTED, null), FROM);
        persistPaid(order(22, OrderStatus.CANCELED, null), FROM);
        persistPaid(order(23, OrderStatus.SHIPPING, null), FROM); // 구형 출고 주문은 출고 시각이 없을 수 있다.
        persistPaid(order(24, OrderStatus.PREPARING, FROM), FROM); // 저장된 출고 시각을 우선한다.
        persistPaid(order(25, OrderStatus.PAID, null), FROM);
        persistPaid(order(26, OrderStatus.MAKING, null), FROM);
        Order openCancellation = order(27, OrderStatus.PREPARING, null);
        long openPaymentId = persistPaid(openCancellation, FROM);
        claims.insert(cancellation(openCancellation, openPaymentId));
        Order failedCancellation = order(28, OrderStatus.PREPARING, null);
        long failedPaymentId = persistPaid(failedCancellation, FROM);
        Claim failed = claims.insert(cancellation(failedCancellation, failedPaymentId));
        claims.update(failed.failRefund("TEST_REFUND_FAILED"));
        Order unsettledCancellation = order(29, OrderStatus.PREPARING, null);
        long unsettledPaymentId = persistPaid(unsettledCancellation, FROM);
        Claim unsettled = claims.insert(cancellation(unsettledCancellation, unsettledPaymentId));
        Claim refunded = claims.update(unsettled.markRefunded(CUTOFF));
        claims.update(refunded.failRestoration(Claim.ORDER_STATUS_UNEXPECTED));
        Order restorationFailed = order(30, OrderStatus.PREPARING, null);
        long restorationPaymentId = persistPaid(restorationFailed, FROM);
        Claim refundPending = claims.insert(cancellation(restorationFailed, restorationPaymentId));
        Claim refundRecorded = claims.update(refundPending.markRefunded(CUTOFF));
        claims.update(refundRecorded.failRestoration("TEST_STOCK_RESTORE_FAILED"));
        persistPaid(order(31, OrderStatus.PREPARING, null), FROM);
        commitFixturesAndResetStatistics();

        var result = useCase.read(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 10));

        assertThat(result.candidates()).containsExactly(new Candidate(30, FROM), new Candidate(31, FROM));
        assertThat(result.missingApprovalEvidence()).isFalse();
    }

    @Test
    void reportsMissingApprovalSeparatelyAndNeverUsesRejectedApprovalTime() {
        entityManager.persist(orders.toEntity(order(41, OrderStatus.PREPARING, null)));
        Order rejected = order(42, OrderStatus.PREPARING, null);
        entityManager.persist(orders.toEntity(rejected));
        entityManager.persist(payments.toEntity(OrderPayment.rejected(ids.incrementAndGet(), rejected.id(),
            ids.incrementAndGet(), rejected.memberId(), rejected.quote().totalAmount(), BEFORE_CUTOFF,
            OrderPayment.Result.REJECTED_PAYMENT_NOT_DONE, UUID.randomUUID())));
        persistPaid(order(43, OrderStatus.PREPARING, null), CUTOFF);
        commitFixturesAndResetStatistics();

        var result = useCase.read(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 10));

        assertThat(result.candidates()).isEmpty();
        assertThat(result.truncated()).isFalse();
        assertThat(result.missingApprovalEvidence()).isTrue();
    }

    @Test
    void returnsAStableBoundedProjectionWithoutWritingOrLoadingEntities() {
        persistPaid(order(53, OrderStatus.PREPARING, null), FROM);
        persistPaid(order(52, OrderStatus.PREPARING, null), BEFORE_CUTOFF);
        persistPaid(order(51, OrderStatus.PREPARING, null), FROM);
        Statistics statistics = commitFixturesAndResetStatistics();

        var result = useCase.read(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 2));

        assertThat(result.candidates()).containsExactly(new Candidate(51, FROM), new Candidate(53, FROM));
        assertThat(result.truncated()).isTrue();
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(2);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(statistics.getEntityInsertCount()).isZero();
        assertThat(statistics.getEntityUpdateCount()).isZero();
        assertThat(statistics.getEntityDeleteCount()).isZero();

        TestTransaction.start();
        var unchanged = entityManager.find(OrderEntity.class, 51L);
        assertThat(unchanged.getStatus()).isEqualTo(OrderStatus.PREPARING);
        assertThat(unchanged.getShippedAt()).isNull();
        assertThat(unchanged.getStockReservationId()).isEqualTo(51L);
    }

    @Test
    void rejectsInvalidOrFutureBoundsBeforeReading() {
        Statistics statistics = commitFixturesAndResetStatistics();
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderOverdueFulfillmentQuery(FROM, FROM, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderOverdueFulfillmentQuery(FROM.minus(Duration.ofDays(32)), FROM, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderOverdueFulfillmentQuery(FROM.plusNanos(1), CUTOFF, 1));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 51));
        assertThatIllegalArgumentException().isThrownBy(() -> useCase.read(new OrderOverdueFulfillmentQuery(FROM, NOW.plusSeconds(1), 1)));
        assertThat(statistics.getPrepareStatementCount()).isZero();
    }

    private Order order(long id, OrderStatus status, Instant shippedAt) {
        Order placed = Order.place(id, 7L, domesticQuote(quoteLine(10, 100, 2)), ids::incrementAndGet, address("KR"), id, FROM);
        return withStatus(placed, status, shippedAt, null);
    }

    private static Order withStatus(Order order, OrderStatus status, Instant shippedAt, Long version) {
        return new Order(order.id(), order.memberId(), status, order.quote(), order.itemIds(), order.shippingAddress(),
            order.stockReservationId(), order.paymentDueAt(), shippedAt, null, null, version);
    }

    private long persistPaid(Order order, Instant approvedAt) {
        entityManager.persist(orders.toEntity(order));
        Order paid = withStatus(order, OrderStatus.PAID, null, null);
        long paymentId = ids.incrementAndGet();
        entityManager.persist(payments.toEntity(OrderPayment.paid(ids.incrementAndGet(), paid, paymentId, paid.quote().totalAmount(),
            approvedAt, UUID.randomUUID())));
        return paymentId;
    }

    private Claim cancellation(Order order, long paymentId) {
        return Claim.requestCancellation(ids.incrementAndGet(), withStatus(order, order.status(), null, 0L), paymentId,
            order.quote().totalAmount(), OrderCancelReason.CHANGE_OF_MIND, ids::incrementAndGet, CUTOFF, Duration.ofMinutes(1));
    }

    private Statistics commitFixturesAndResetStatistics() {
        Statistics statistics = entityManager.getEntityManager().getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        TestTransaction.flagForCommit();
        TestTransaction.end();
        statistics.clear();
        return statistics;
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
