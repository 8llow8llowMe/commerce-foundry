package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.application.mapper.ClaimMapper;
import com.commercefoundry.domainlayer.order.application.mapper.OrderMapperImpl;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderAdminProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderFulfillmentProcessor;
import com.commercefoundry.domainlayer.order.support.OrderAdminPersistenceContract;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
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

/** 어드민 주문 관리 영속성 계약을 PostgreSQL 17 로 돌린다 — 운영 DDL 스냅숏으로 버전 충돌 · 파생 쿼리 · {@code timestamptz} 기간 조건을 본다. Docker 가 없으면 건너뛴다. */
@DataJpaTest
@EnabledWithDockerOrOnCi
@ResourceLock(OrderProjectionTestPostgres.RESOURCE_LOCK)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false"
})
@Import({
    OrderServiceFeaturesConfig.class,
    OrderRepositoryAdapter.class,
    OrderMapperImpl.class,
    ClaimRepositoryAdapter.class,
    ClaimMapper.class,
    OrderAdminProcessor.class,
    OrderFulfillmentProcessor.class,
    OrderAdminH2Test.Config.class
})
class OrderAdminPostgresTest extends OrderAdminPersistenceContract {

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
