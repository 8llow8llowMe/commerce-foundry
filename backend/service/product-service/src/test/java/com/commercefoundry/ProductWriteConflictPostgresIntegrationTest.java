package com.commercefoundry;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductCatalogRepositoryTestPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 운영과 같은 DB 의 스냅숏 · 잠금 시간 초과로 같은 계약을 확인한다. */
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductCatalogRepositoryTestPostgres.RESOURCE_LOCK)
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ProductWriteConflictPostgresIntegrationTest extends ProductWriteConflictIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductCatalogRepositoryTestPostgres.container();

    @BeforeAll
    @AfterAll
    static void verifySharedDatabase(@Autowired JdbcTemplate jdbc) {
        ProductEditPostgresAssertions.assertCleanDatabase(jdbc);
    }
}
