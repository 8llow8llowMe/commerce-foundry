package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse.Candidate;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.HighValueOrderReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.HighValueOrderReviewInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.HighValueOrderReviewProcessor;
import com.commercefoundry.domainlayer.order.support.HighValueOrderReviewQueryContract;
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
 * 커밋된 스냅숏({@code ddl/order-schema.sql})의 PostgreSQL 17 에서 같은 고액 주문 검토 후보 계약을 본다 (#224).
 * 실제 조회 실패(잠금 대기 초과)가 503 {@code ORDER_085} 으로 바뀌고 잠금이 풀린 뒤 같은 요청이 정상으로 돌아오는지도 본다.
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
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, HighValueOrderReviewQueryAdapter.class,
    HighValueOrderReviewProcessor.class, HighValueOrderReviewInternalFacade.class, HighValueOrderReviewInternalPresenter.class,
    HighValueOrderReviewQueryContract.FixedClock.class})
class HighValueOrderReviewPostgresTest extends HighValueOrderReviewQueryContract {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    @Autowired private HighValueOrderReviewInternalUseCase internalUseCase;
    @Autowired private DataSource dataSource;

    @Test
    void translatesAnActualPostgresReadFailureAndSucceedsAfterTheLockIsReleased() throws SQLException {
        long orderId = 9_007_199_254_740_993L;
        order(orderId, KRW, MIN_KRW);

        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.orders in access exclusive mode");

                assertThatThrownBy(() -> internalUseCase.read(FROM, CUTOFF, MIN_KRW, MIN_USD, 0, 1)).isInstanceOfSatisfying(OrderException.class, exception -> {
                    assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.HIGH_VALUE_ORDER_REVIEW_QUERY_UNAVAILABLE);
                    assertThat(NestedExceptionUtils.getMostSpecificCause(exception))
                        .isInstanceOfSatisfying(SQLException.class, cause -> assertThat(cause.getSQLState()).isEqualTo("55P03"));
                });
            } finally {
                blocker.rollback();
            }
        }

        var recovered = internalUseCase.read(FROM, CUTOFF, MIN_KRW, MIN_USD, 0, 1);
        assertThat(recovered.candidates()).containsExactly(new Candidate(Long.toString(orderId), FROM));
        assertThat(recovered.truncated()).isFalse();
    }
}
