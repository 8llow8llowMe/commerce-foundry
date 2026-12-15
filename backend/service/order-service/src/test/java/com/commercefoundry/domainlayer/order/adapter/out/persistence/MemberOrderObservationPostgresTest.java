package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse.ClaimStatusCount;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse.OrderStatusCount;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.MemberOrderObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.port.in.MemberOrderObservationInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.MemberOrderObservationQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.service.MemberOrderObservationInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.MemberOrderObservationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 회원 범위 주문 · 클레임 상태 관측(#884 BE-2) — 실제 PostgreSQL 17 에서 JPQL 두 집계 · REPEATABLE READ 스냅숏 · 읽기 전용을 본다. 값은 모두 가짜다.
 * 다른 회원의 주문 · 클레임을 섞고 대상 회원만 세는지, 부분 클레임 여럿을 클레임별로 세는지, 환불 실패 세 분류를 나누는지 본다.
 */
@DataJpaTest
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders",
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, MemberOrderObservationQueryAdapter.class, MemberOrderObservationProcessor.class,
    MemberOrderObservationInternalFacade.class, MemberOrderObservationInternalPresenter.class, MemberOrderObservationPostgresTest.Fixtures.class})
class MemberOrderObservationPostgresTest {

    private static final Instant NOW = Instant.parse("2026-12-15T01:00:00.123456789Z");
    private static final long MEMBER = 7001;
    private static final long OTHER_MEMBER = 7002;
    private static final long MEMBER_WITHOUT_ORDERS = 7003;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired private MemberOrderObservationInternalUseCase useCase;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private long claimIds = 9000;

    @BeforeEach
    void clean() {
        jdbc.update("delete from orders.claim");
        jdbc.update("delete from orders.orders");
        Fixtures.betweenQueries = () -> { };
    }

    @AfterEach
    void resetHook() {
        Fixtures.betweenQueries = () -> { };
    }

    @Test
    @DisplayName("대상 회원 주문만 상태별로 세고, 부분 클레임은 클레임별로 세며, REFUND_FAILED 는 세 분류로 나눈다")
    void countsOnlyTheMembersOrdersAndClaims() {
        seedMemberAndOtherMember();
        List<Map<String, Object>> ordersBefore = jdbc.queryForList("select id, status, version, updated_at from orders.orders order by id");
        List<Map<String, Object>> claimsBefore = jdbc.queryForList("select id, status, failure_code, version, updated_at from orders.claim order by id");
        Statistics statistics = resetStatistics();

        MemberOrderObservationInternalResponse response = useCase.observe(MEMBER);

        assertThat(response.observedAt()).isEqualTo(Instant.parse("2026-12-15T01:00:00.123456Z"));
        assertThat(response.orderStatusCounts()).extracting(OrderStatusCount::status)
            .containsExactly(Arrays.stream(OrderStatus.values()).map(Enum::name).toArray(String[]::new));
        assertThat(response.orderStatusCounts()).filteredOn(count -> count.count() > 0).containsExactly(
            new OrderStatusCount("PENDING_PAYMENT", 1),
            new OrderStatusCount("EXPIRED", 1),
            new OrderStatusCount("PAID", 1),
            new OrderStatusCount("DELIVERED", 1),
            new OrderStatusCount("CANCEL_REQUESTED", 1),
            new OrderStatusCount("RETURN_REQUESTED", 1));
        assertThat(response.claimStatusCounts()).containsExactly(
            new ClaimStatusCount("RETURN", "REQUESTED", null, 1),
            new ClaimStatusCount("RETURN", "REFUND_FAILED", "UNCONFIRMED", 1),
            new ClaimStatusCount("CANCELLATION", "REQUESTED", null, 2),
            new ClaimStatusCount("CANCELLATION", "COMPLETED", null, 1),
            new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "UNCONFIRMED", 1),
            new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "WAITING", 1),
            new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "OTHER", 2),
            new ClaimStatusCount("CANCELLATION", "RESTORATION_FAILED", null, 1));

        assertThat(statistics.getPrepareStatementCount()).as("주문 집계 · 클레임 집계 두 문장뿐이다(N+1 없음)").isEqualTo(2);
        assertThat(statistics.getEntityLoadCount()).isZero();
        assertThat(jdbc.queryForList("select id, status, version, updated_at from orders.orders order by id")).isEqualTo(ordersBefore);
        assertThat(jdbc.queryForList("select id, status, failure_code, version, updated_at from orders.claim order by id")).isEqualTo(claimsBefore);
    }

    @Test
    @DisplayName("주문이 없는 회원은 주문 상태가 모두 0 이고 클레임은 빈 목록이다")
    void memberWithoutOrdersIsAllZero() {
        seedMemberAndOtherMember();

        MemberOrderObservationInternalResponse response = useCase.observe(MEMBER_WITHOUT_ORDERS);

        assertThat(response.orderStatusCounts()).hasSize(OrderStatus.values().length).allSatisfy(count -> assertThat(count.count()).isZero());
        assertThat(response.claimStatusCounts()).isEmpty();
    }

    @Test
    @DisplayName("두 집계는 한 REPEATABLE READ 스냅숏이다 — 주문 집계 뒤 다른 연결이 커밋한 클레임은 같은 관측에 보이지 않고 다음 관측에 보인다")
    void bothAggregatesShareOneSnapshot() {
        order(301, MEMBER, OrderStatus.PAID);
        claim(301, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, null);
        Fixtures.betweenQueries = () -> commitOnAnotherConnection(301, Claim.Status.REQUESTED);

        MemberOrderObservationInternalResponse first = useCase.observe(MEMBER);
        Fixtures.betweenQueries = () -> { };
        MemberOrderObservationInternalResponse second = useCase.observe(MEMBER);

        assertThat(jdbc.queryForObject("select count(*) from orders.claim where order_id = 301", Long.class)).isEqualTo(2);
        assertThat(first.claimStatusCounts()).containsExactly(new ClaimStatusCount("CANCELLATION", "REQUESTED", null, 1));
        assertThat(second.claimStatusCounts()).containsExactly(new ClaimStatusCount("CANCELLATION", "REQUESTED", null, 2));
    }

    /** 대상 회원 주문 여섯 건 · 클레임 열 건, 다른 회원 주문 세 건 · 클레임 두 건. */
    private void seedMemberAndOtherMember() {
        order(101, MEMBER, OrderStatus.PENDING_PAYMENT);
        order(102, MEMBER, OrderStatus.PAID);
        claim(102, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, null);
        claim(102, Claim.Type.CANCELLATION, Claim.Status.REQUESTED, null);
        claim(102, Claim.Type.CANCELLATION, Claim.Status.COMPLETED, null);
        claim(102, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED);
        order(103, MEMBER, OrderStatus.EXPIRED);
        order(104, MEMBER, OrderStatus.DELIVERED);
        claim(104, Claim.Type.RETURN, Claim.Status.REQUESTED, null);
        order(105, MEMBER, OrderStatus.CANCEL_REQUESTED);
        claim(105, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, Claim.REFUND_BLOCKED_CODE);
        claim(105, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, "PAYMENT_012");
        claim(105, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, "PAYMENT_017");
        claim(105, Claim.Type.CANCELLATION, Claim.Status.RESTORATION_FAILED, "RESTORATION_UNCONFIRMED");
        order(106, MEMBER, OrderStatus.RETURN_REQUESTED);
        claim(106, Claim.Type.RETURN, Claim.Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED);

        order(201, OTHER_MEMBER, OrderStatus.PAID);
        claim(201, Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED);
        order(202, OTHER_MEMBER, OrderStatus.DELIVERED);
        claim(202, Claim.Type.RETURN, Claim.Status.REQUESTED, null);
        order(203, OTHER_MEMBER, OrderStatus.PENDING_PAYMENT);
    }

    private void order(long id, long memberId, OrderStatus status) {
        Timestamp now = Timestamp.from(NOW);
        jdbc.update("""
            insert into orders.orders (id, created_at, updated_at, items_amount, items_currency, member_id, payment_due_at,
                shipping_base_fee_amount, shipping_base_fee_currency, shipping_fee_amount, shipping_fee_currency,
                shipping_free_shipping_applied, shipping_policy_version, shipping_remote_area_surcharge_amount,
                shipping_remote_area_surcharge_currency, shipping_scope, status, stock_reservation_id, total_amount, total_currency, version)
            values (?, ?, ?, 1000, 'KRW', ?, ?, 0, 'KRW', 0, 'KRW', false, 1, 0, 'KRW', 'DOMESTIC', ?, ?, 1000, 'KRW', 3)
            """, id, now, now, memberId, now, status.name(), id);
    }

    private void claim(long orderId, Claim.Type type, Claim.Status status, String failureCode) {
        try (Connection connection = dataSource.getConnection()) {
            insertClaim(connection, claimIds++, orderId, type, status, failureCode);
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** 관측 트랜잭션과 다른 연결에서 자동 커밋한다 — 관측 트랜잭션 도중 다른 트랜잭션의 커밋을 흉내 낸다. */
    private void commitOnAnotherConnection(long orderId, Claim.Status status) {
        claim(orderId, Claim.Type.CANCELLATION, status, null);
    }

    /** 스키마 CHECK 를 지키는 최소 클레임 — 반품 승인 이후 상태는 승인 칸, 대기 상태는 다음 시각, 종결 실패는 실패 코드를 채운다. */
    private static void insertClaim(Connection connection, long id, long orderId, Claim.Type type, Claim.Status status, String failureCode)
        throws SQLException {
        boolean returnApproved = type == Claim.Type.RETURN && status != Claim.Status.REQUESTED && status != Claim.Status.REJECTED;
        boolean paymentBound = type == Claim.Type.CANCELLATION || returnApproved;
        boolean awaiting = type == Claim.Type.CANCELLATION
            ? status == Claim.Status.REQUESTED || status == Claim.Status.REFUNDED
            : status == Claim.Status.APPROVED || status == Claim.Status.REFUNDED;
        Timestamp now = Timestamp.from(NOW);
        try (PreparedStatement statement = connection.prepareStatement("""
            insert into orders.claim (id, order_id, request_key, type, status, attempt_count, payment_id, expected_refund_amount, expected_refund_currency,
                next_attempt_at, failure_code, approved_at, approved_by_member_id, restock, deduction_amount, return_fault, version, created_at, updated_at)
            values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 2, ?, ?)
            """)) {
            statement.setLong(1, id);
            statement.setLong(2, orderId);
            statement.setObject(3, UUID.randomUUID());
            statement.setString(4, type.name());
            statement.setString(5, status.name());
            statement.setObject(6, paymentBound ? 1L : null);
            statement.setObject(7, paymentBound ? 1000L : null);
            statement.setString(8, paymentBound ? "KRW" : null);
            statement.setTimestamp(9, awaiting ? now : null);
            statement.setString(10, status.isFailed() ? failureCode : null);
            statement.setTimestamp(11, returnApproved ? now : null);
            statement.setObject(12, returnApproved ? 1L : null);
            statement.setObject(13, returnApproved ? Boolean.TRUE : null);
            statement.setObject(14, returnApproved ? 0L : null);
            statement.setString(15, returnApproved ? "SELLER" : null);
            statement.setTimestamp(16, now);
            statement.setTimestamp(17, now);
            statement.executeUpdate();
        }
    }

    private Statistics resetStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    @TestConfiguration
    static class Fixtures {

        /** 주문 집계와 클레임 집계 사이에 끼워 넣는 동작 — 스냅숏 시험만 쓴다. */
        static volatile Runnable betweenQueries = () -> { };

        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }

        /** 실제 어댑터를 감싸 두 문장 사이에 끼어들 수 있게 한다. Processor 는 이 빈을 받는다. */
        @Bean
        @Primary
        MemberOrderObservationQueryPort hookedMemberOrderObservationQueryPort(MemberOrderObservationQueryAdapter adapter) {
            return new MemberOrderObservationQueryPort() {
                @Override
                public List<MemberOrderStatusCountQueryResult> countOrdersByStatus(long memberId) {
                    List<MemberOrderStatusCountQueryResult> result = adapter.countOrdersByStatus(memberId);
                    betweenQueries.run();
                    return result;
                }

                @Override
                public List<MemberClaimStatusCountQueryResult> countClaimsByStatus(long memberId) {
                    return adapter.countClaimsByStatus(memberId);
                }
            };
        }
    }
}
