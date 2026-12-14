package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderOverdueFulfillmentInternalPresenter;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.ClaimRepositoryAdapter;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.OrderOverdueFulfillmentQueryAdapter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.mapper.ClaimMapper;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapperImpl;
import com.commercefoundry.domainlayer.order.application.mapper.OrderPaymentMapperImpl;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRepositoryPort;
import com.commercefoundry.domainlayer.order.application.service.OrderOverdueFulfillmentInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderOverdueFulfillmentProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderCancelReason;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'"
})
@Sql(statements = {"delete from orders.claim_item", "delete from orders.claim", "delete from orders.order_payment", "delete from orders.orders"},
    executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD, config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, OrderOverdueFulfillmentQueryAdapter.class,
    OrderOverdueFulfillmentProcessor.class, OrderOverdueFulfillmentInternalFacade.class, OrderOverdueFulfillmentInternalPresenter.class,
    ClaimRepositoryAdapter.class, ClaimMapper.class, OrderOverdueFulfillmentInternalPostgresTest.FixedClock.class})
class OrderOverdueFulfillmentInternalPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = Instant.parse("2026-11-02T00:00:00.000001Z");
    private static final long FIRST = 9_007_199_254_740_993L;

    @Autowired private OrderOverdueFulfillmentInternalUseCase useCase;
    @Autowired private ClaimRepositoryPort claims;
    @Autowired private DataSource dataSource;
    @Autowired private EntityManager entityManager;
    @Autowired private PlatformTransactionManager transactionManager;

    private final AtomicLong fixtureIds = new AtomicLong(1000L);
    private final OrderMapperImpl orders = new OrderMapperImpl();
    private final OrderPaymentMapperImpl payments = new OrderPaymentMapperImpl();

    @Test
    void preservesPostgresMicrosecondBoundsAndReportsIncompleteEvidence() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            persistApproved(FIRST - 1, FROM.minus(1, ChronoUnit.MICROS));
            persistApproved(FIRST, FROM);
            persistApproved(FIRST + 1, CUTOFF.minus(1, ChronoUnit.MICROS));
            persistApproved(FIRST + 2, CUTOFF);
            entityManager.persist(orders.toEntity(order(FIRST + 3, OrderStatus.PREPARING)));
        });

        var result = useCase.read(FROM, CUTOFF, 50);
        assertThat(result.candidates()).containsExactly(new Candidate(Long.toString(FIRST), FROM),
            new Candidate(Long.toString(FIRST + 1), CUTOFF.minus(1, ChronoUnit.MICROS)));
        assertThat(result.truncated()).isFalse();
        assertThat(result.missingApprovalEvidence()).isTrue();
        assertThat(useCase.read(FROM, CUTOFF, 1).truncated()).isTrue();
    }

    @Test
    void excludesOnlyTheHeldOrderAfterTheCancellationHoldCommits() {
        Instant firstApproval = FROM.plusSeconds(1);
        Instant secondApproval = FROM.plusSeconds(2);
        Order heldOrder = order(FIRST, OrderStatus.PREPARING);
        var writer = new TransactionTemplate(transactionManager);
        long paymentId = writer.execute(status -> {
            long heldPaymentId = persistApproved(heldOrder, firstApproval);
            persistApproved(FIRST + 1, secondApproval);
            entityManager.persist(orders.toEntity(order(FIRST + 2, OrderStatus.PREPARING)));
            return heldPaymentId;
        });
        Claim hold = Claim.requestCancellation(fixtureIds.incrementAndGet(), withStatus(heldOrder, OrderStatus.PREPARING, 0L), paymentId,
            heldOrder.quote().totalAmount(), OrderCancelReason.CHANGE_OF_MIND, fixtureIds::incrementAndGet, CUTOFF, Duration.ofMinutes(1));
        var first = new Candidate(Long.toString(FIRST), firstApproval);
        var second = new Candidate(Long.toString(FIRST + 1), secondApproval);
        var beforeHold = new OrderOverdueFulfillmentInternalResponse(List.of(first, second), false, true);

        assertThat(useCase.read(FROM, CUTOFF, 50)).as("before writing the cancellation hold").isEqualTo(beforeHold);

        writer.executeWithoutResult(status -> {
            assertThat(claims.insert(hold).holdsFulfillment()).isTrue();
            assertThat(useCase.read(FROM, CUTOFF, 50)).as("before the cancellation hold rolls back").isEqualTo(beforeHold);
            status.setRollbackOnly();
        });
        assertThat(useCase.read(FROM, CUTOFF, 50)).as("after rollback").isEqualTo(beforeHold);

        writer.executeWithoutResult(status -> {
            assertThat(claims.insert(hold).holdsFulfillment()).isTrue();
            assertThat(useCase.read(FROM, CUTOFF, 50)).as("before the cancellation hold commits").isEqualTo(beforeHold);
        });
        assertThat(useCase.read(FROM, CUTOFF, 50)).as("after commit")
            .isEqualTo(new OrderOverdueFulfillmentInternalResponse(List.of(second), false, true));
    }

    @Test
    void translatesAnActualPostgresReadFailureAndSucceedsAfterTheLockIsReleased() throws SQLException {
        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.order_payment in access exclusive mode");

                assertThatThrownBy(() -> useCase.read(FROM, CUTOFF, 1)).isInstanceOfSatisfying(OrderException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.OVERDUE_FULFILLMENT_QUERY_UNAVAILABLE);
                    assertThat(NestedExceptionUtils.getMostSpecificCause(exception))
                        .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getSQLState()).isEqualTo("55P03"));
                });
            } finally {
                blocker.rollback();
            }
        }

        var recovered = useCase.read(FROM, CUTOFF, 1);
        assertThat(recovered.candidates()).isEmpty();
        assertThat(recovered.truncated()).isFalse();
        assertThat(recovered.missingApprovalEvidence()).isFalse();
    }

    private void persistApproved(long orderId, Instant approvedAt) {
        persistApproved(order(orderId, OrderStatus.PREPARING), approvedAt);
    }

    private long persistApproved(Order placed, Instant approvedAt) {
        entityManager.persist(orders.toEntity(placed));
        Order paid = withStatus(placed, OrderStatus.PAID, null);
        long paymentId = fixtureIds.incrementAndGet();
        entityManager.persist(payments.toEntity(OrderPayment.paid(fixtureIds.incrementAndGet(), paid, paymentId,
            paid.quote().totalAmount(), approvedAt, UUID.randomUUID())));
        return paymentId;
    }

    private Order order(long id, OrderStatus status) {
        return withStatus(Order.place(id, 7L, domesticQuote(quoteLine(10, 100, 2)), fixtureIds::incrementAndGet,
            address("KR"), id, FROM), status, null);
    }

    private static Order withStatus(Order order, OrderStatus status, Long version) {
        return new Order(order.id(), order.memberId(), status, order.quote(), order.itemIds(), order.shippingAddress(),
            order.stockReservationId(), order.paymentDueAt(), null, null, null, version);
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(CUTOFF, ZoneOffset.UTC);
        }
    }
}
