package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.APPROVED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.COMPLETED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUNDED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REFUND_FAILED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REJECTED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.REQUESTED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.RESTORATION_FAILED;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Type.CANCELLATION;
import static com.commercefoundry.domainlayer.order.domain.model.Claim.Type.RETURN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.UnresolvedReturnReviewProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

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
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, UnresolvedReturnReviewQueryAdapter.class,
    UnresolvedReturnReviewProcessor.class, UnresolvedReturnReviewPostgresTest.FixedClock.class})
class UnresolvedReturnReviewPostgresTest {

    private static final Instant FROM = Instant.parse("2026-11-27T00:00:00.123456Z");
    private static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00.123456Z");
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00.123456Z");
    private static final Instant LAST_MICROSECOND = CUTOFF.minus(1, ChronoUnit.MICROS);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired private UnresolvedReturnReviewUseCase useCase;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    void clearClaims() {
        jdbc.update("delete from orders.claim");
    }

    @Test
    void readsOneBoundedProjectionInRequestedAtThenClaimIdOrder() {
        requested(15, LAST_MICROSECOND);
        requested(16, FROM.plus(1, ChronoUnit.MICROS));
        requested(12, FROM);
        requested(11, FROM);
        requested(10, FROM.minus(1, ChronoUnit.MICROS));
        requested(13, CUTOFF);
        requested(14, CUTOFF.plus(1, ChronoUnit.MICROS));
        Statistics statistics = resetStatistics();

        var page = useCase.read(new UnresolvedReturnReviewQuery(FROM, CUTOFF, 2));

        assertThat(page.candidates()).containsExactly(
            new Candidate(11, orderId(11), REQUESTED, FROM, null, 0, null),
            new Candidate(12, orderId(12), REQUESTED, FROM, null, 0, null));
        assertThat(page.truncated()).isTrue();
        assertThat(statistics.getPrepareStatementCount()).isOne();
        assertThat(statistics.getEntityLoadCount()).isZero();
        String[] queries = statistics.getQueries();
        assertThat(queries).hasSize(1);
        assertThat(statistics.getQueryStatistics(queries[0]).getExecutionRowCount()).isEqualTo(3);

        var exact = useCase.read(new UnresolvedReturnReviewQuery(FROM, CUTOFF, 4));

        assertThat(exact.candidates()).extracting(Candidate::claimId).containsExactly(11L, 12L, 16L, 15L);
        assertThat(exact.candidates().getLast().requestedAt()).isEqualTo(LAST_MICROSECOND);
        assertThat(exact.truncated()).isFalse();
    }

    @Test
    void selectsCurrentReturnStatusesAndTheirStoredEvidence() {
        Instant approval = CUTOFF.plus(1, ChronoUnit.MICROS);
        Instant refundNext = NOW.plusSeconds(300);
        Instant restorationNext = NOW.plusSeconds(600);
        insertClaim(21, RETURN, APPROVED, FROM, approval, 2, refundNext);
        insertClaim(22, RETURN, REFUNDED, FROM, approval, 3, restorationNext);
        insertClaim(23, RETURN, REFUND_FAILED, FROM, approval, 48, null);
        insertClaim(24, RETURN, RESTORATION_FAILED, FROM, approval, 47, null);
        insertClaim(25, RETURN, COMPLETED, FROM, approval, 0, null);
        insertClaim(26, RETURN, REJECTED, FROM, null, 0, null);
        insertClaim(27, CANCELLATION, REFUNDED, FROM, null, 1, restorationNext);

        var page = useCase.read(new UnresolvedReturnReviewQuery(FROM, CUTOFF, 50));

        assertThat(page.candidates()).containsExactly(
            new Candidate(21, orderId(21), APPROVED, FROM, approval, 2, refundNext),
            new Candidate(22, orderId(22), REFUNDED, FROM, approval, 3, restorationNext),
            new Candidate(23, orderId(23), REFUND_FAILED, FROM, approval, 48, null),
            new Candidate(24, orderId(24), RESTORATION_FAILED, FROM, approval, 47, null));
        assertThat(page.truncated()).isFalse();
    }

    @Test
    void completedReturnDisappearsFromSameWindowOnlyAfterCommit() {
        Instant approvedAt = FROM.plusSeconds(30);
        Instant nextAttemptAt = NOW.plusSeconds(300);
        insertClaim(31, RETURN, REFUNDED, FROM, approvedAt, 3, nextAttemptAt);
        var query = new UnresolvedReturnReviewQuery(FROM, CUTOFF, 10);
        var unresolved = new UnresolvedReturnReviewInfo(
            List.of(new Candidate(31, orderId(31), REFUNDED, FROM, approvedAt, 3, nextAttemptAt)), false);
        var writer = new TransactionTemplate(transactions);
        String completeReturnSql = """
            update orders.claim
            set status = 'COMPLETED', next_attempt_at = null, version = version + 1
            where id = ?
            """;

        assertThat(useCase.read(query)).as("before completion").isEqualTo(unresolved);

        writer.executeWithoutResult(status -> {
            assertThat(jdbc.update(completeReturnSql, 31L)).isOne();
            assertThat(useCase.read(query)).as("while completion is uncommitted").isEqualTo(unresolved);
            status.setRollbackOnly();
        });

        assertThat(useCase.read(query)).as("after rollback").isEqualTo(unresolved);

        writer.executeWithoutResult(status -> assertThat(jdbc.update(completeReturnSql, 31L)).isOne());

        var afterCommit = useCase.read(query);
        assertThat(afterCommit.candidates()).isEmpty();
        assertThat(afterCommit.truncated()).isFalse();
    }

    @Test
    void distinguishesEmptyWindowFromInvalidOrFutureInput() {
        Statistics statistics = resetStatistics();
        assertThatIllegalArgumentException().isThrownBy(() -> useCase.read(
            new UnresolvedReturnReviewQuery(FROM, NOW.plus(1, ChronoUnit.MICROS), 10)));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(null, CUTOFF, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM, null, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM.plusNanos(1), CUTOFF, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM, CUTOFF.plusNanos(1), 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(Instant.EPOCH.minusSeconds(1), Instant.EPOCH, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(CUTOFF, CUTOFF, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(CUTOFF, FROM, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM, FROM.plus(Duration.ofDays(31)).plus(1, ChronoUnit.MICROS), 10));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM, CUTOFF, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new UnresolvedReturnReviewQuery(FROM, CUTOFF, 51));
        assertThat(statistics.getPrepareStatementCount()).isZero();

        var empty = useCase.read(new UnresolvedReturnReviewQuery(NOW.minus(Duration.ofDays(31)), NOW, 1));
        assertThat(empty.candidates()).isEmpty();
        assertThat(empty.truncated()).isFalse();
    }

    private Statistics resetStatistics() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        return statistics;
    }

    private void requested(long id, Instant at) {
        insertClaim(id, RETURN, REQUESTED, at, null, 0, null);
    }

    private void insertClaim(long id, Claim.Type type, Claim.Status status, Instant requestedAt, Instant approvedAt, int attempts, Instant nextAttemptAt) {
        boolean approved = approvedAt != null;
        boolean hasPayment = approved || type == CANCELLATION;
        String failureCode = switch (status) {
            case REFUND_FAILED -> "REFUND_UNCONFIRMED";
            case RESTORATION_FAILED -> "RESTORATION_UNCONFIRMED";
            default -> null;
        };
        jdbc.update("""
            insert into orders.claim (
                id, order_id, request_key, type, status, created_at, updated_at, approved_at, approved_by_member_id, restock,
                deduction_amount, return_fault, attempt_count, next_attempt_at, failure_code, payment_id, expected_refund_amount, expected_refund_currency, version
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0)
            """, id, orderId(id), new UUID(0, id), type.name(), status.name(), timestamp(requestedAt), timestamp(NOW), timestamp(approvedAt),
            approved ? 100L : null, approved ? Boolean.TRUE : null, approved ? 0L : null, approved ? "SELLER" : null, attempts,
            timestamp(nextAttemptAt), failureCode, hasPayment ? 200L : null, hasPayment ? 1000L : null, hasPayment ? "KRW" : null);
    }

    private static OffsetDateTime timestamp(Instant at) {
        return at == null ? null : at.atOffset(ZoneOffset.UTC);
    }

    private static long orderId(long claimId) {
        return 1000 + claimId;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}
