package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom.OrderSalesSummaryCustomRepositoryImpl;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
import com.commercefoundry.domainlayer.order.support.OrderReturnTestConfig;
import com.commercefoundry.domainlayer.order.support.OrderSalesSummaryQueryContract;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.OrderProjectionTestPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * 커밋된 스냅숏({@code ddl/order-schema.sql})의 PostgreSQL 17 에서 같은 집계 계약을 확인한다 (#220) — decimal 합산 · 엔티티 조인 · 집계 정렬과
 * 클레임 check 제약을 지킨 픽스처가 실제 스키마에서도 같은 수치를 내는지 본다.
 */
@DataJpaTest
@EnabledWithDockerOrOnCi
@ResourceLock(OrderProjectionTestPostgres.RESOURCE_LOCK)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"
})
@Import({OrderReturnTestConfig.class, QuerydslConfigurer.class, OrderSalesSummaryCustomRepositoryImpl.class, OrderSalesSummaryQueryAdapter.class,
    OrderSalesSummaryProcessor.class})
class OrderSalesSummaryPostgresTest extends OrderSalesSummaryQueryContract {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = OrderProjectionTestPostgres.instance();

    @BeforeAll
    static void assertCleanDatabase(@Autowired JdbcTemplate jdbc) {
        OrderProjectionTestPostgres.assertEmpty(jdbc);
    }

    @AfterAll
    static void cleanCommittedFixtures(@Autowired JdbcTemplate jdbc) {
        OrderProjectionTestPostgres.cleanCommittedFixtures(jdbc);
    }
}
