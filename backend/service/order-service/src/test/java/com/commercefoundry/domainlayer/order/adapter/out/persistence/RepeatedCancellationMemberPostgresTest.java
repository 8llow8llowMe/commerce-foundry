package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.domainlayer.order.domain.model.Claim.Status.COMPLETED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse.Member;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.RepeatedCancellationMemberInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.RepeatedCancellationMemberInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.RepeatedCancellationMemberProcessor;
import com.commercefoundry.domainlayer.order.support.RepeatedCancellationMemberQueryContract;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 커밋된 스냅숏({@code ddl/order-schema.sql})의 PostgreSQL 17 에서 같은 집계 계약을 본다 (#224) — 엔티티 조인 · count(distinct) · having · timestamptz 경계.
 * 실제 조회 실패(잠금 대기 초과)가 503 {@code ORDER_083} 으로 바뀌고 잠금이 풀린 뒤 같은 요청이 정상으로 돌아오는지도 본다.
 */
@DataJpaTest
@ActiveProfiles("test")
@Testcontainers
@EnabledWithDockerOrOnCi
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '500ms'"
})
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, RepeatedCancellationMemberQueryAdapter.class,
    RepeatedCancellationMemberProcessor.class, RepeatedCancellationMemberInternalFacade.class, RepeatedCancellationMemberInternalPresenter.class,
    RepeatedCancellationMemberQueryContract.FixedClock.class})
class RepeatedCancellationMemberPostgresTest extends RepeatedCancellationMemberQueryContract {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired private RepeatedCancellationMemberInternalUseCase internalUseCase;
    @Autowired private DataSource dataSource;

    @Test
    void translatesAnActualPostgresReadFailureAndSucceedsAfterTheLockIsReleased() throws SQLException {
        long memberId = 9_007_199_254_740_993L;
        cancellation(order(memberId), COMPLETED, FROM);
        cancellation(order(memberId), COMPLETED, FROM.plusSeconds(1));

        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.claim in access exclusive mode");

                assertThatThrownBy(() -> internalUseCase.read(FROM, CUTOFF, 2, 0, 1)).isInstanceOfSatisfying(OrderException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.REPEATED_CANCELLATION_MEMBER_QUERY_UNAVAILABLE);
                    assertThat(NestedExceptionUtils.getMostSpecificCause(exception))
                        .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getSQLState()).isEqualTo("55P03"));
                });
            } finally {
                blocker.rollback();
            }
        }

        var recovered = internalUseCase.read(FROM, CUTOFF, 2, 0, 1);
        assertThat(recovered.members()).containsExactly(new Member(Long.toString(memberId), 2, FROM.plusSeconds(1)));
        assertThat(recovered.truncated()).isFalse();
    }
}
