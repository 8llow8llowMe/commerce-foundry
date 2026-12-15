package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.UnresolvedReturnReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.UnresolvedReturnReviewQueryAdapter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.UnresolvedReturnReviewInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.UnresolvedReturnReviewProcessor;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 미처리 반품 internal 조회(#224)가 실제 PostgreSQL 조회 실패를 503 ORDER_073 으로 바꾸고, 잠금 해제 뒤 같은 요청이 정상 후보를 돌려주는지 본다. */
@DataJpaTest
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'"
})
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, UnresolvedReturnReviewQueryAdapter.class,
    UnresolvedReturnReviewProcessor.class, UnresolvedReturnReviewInternalFacade.class, UnresolvedReturnReviewInternalPresenter.class,
    UnresolvedReturnReviewInternalPostgresTest.FixedClock.class})
class UnresolvedReturnReviewInternalPostgresTest {

    private static final Instant FROM = Instant.parse("2026-11-27T00:00:00.123456Z");
    private static final Instant CUTOFF = Instant.parse("2026-11-30T00:00:00.123456Z");
    private static final long CLAIM_ID = 9_007_199_254_740_993L;
    private static final long ORDER_ID = 9_007_199_254_740_995L;

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired private UnresolvedReturnReviewInternalUseCase useCase;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;

    @BeforeEach
    void clearClaims() {
        jdbc.update("delete from orders.claim");
    }

    @Test
    void translatesAnActualPostgresReadFailureAndSucceedsAfterTheLockIsReleased() throws SQLException {
        jdbc.update("""
            insert into orders.claim (
                id, order_id, request_key, type, status, created_at, updated_at, attempt_count, version
            ) values (?, ?, ?, 'RETURN', 'REQUESTED', ?, ?, 0, 0)
            """, CLAIM_ID, ORDER_ID, new UUID(0, 1), FROM.atOffset(ZoneOffset.UTC), CUTOFF.atOffset(ZoneOffset.UTC));

        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.claim in access exclusive mode");

                assertThatThrownBy(() -> useCase.read(FROM, CUTOFF, 1)).isInstanceOfSatisfying(OrderException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.UNRESOLVED_RETURN_REVIEW_QUERY_UNAVAILABLE);
                    assertThat(NestedExceptionUtils.getMostSpecificCause(exception))
                        .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getSQLState()).isEqualTo("55P03"));
                });
            } finally {
                blocker.rollback();
            }
        }

        var recovered = useCase.read(FROM, CUTOFF, 1);
        assertThat(recovered.candidates()).containsExactly(
            new Candidate(Long.toString(CLAIM_ID), Long.toString(ORDER_ID), "REQUESTED", FROM, null, 0, null));
        assertThat(recovered.truncated()).isFalse();
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(CUTOFF, ZoneOffset.UTC);
        }
    }
}
