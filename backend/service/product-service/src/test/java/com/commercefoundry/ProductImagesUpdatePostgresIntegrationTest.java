package com.commercefoundry;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductCatalogRepositoryTestPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Production engine executes every inherited ordering, CAS and rollback contract. */
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(ProductCatalogRepositoryTestPostgres.RESOURCE_LOCK)
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=validate")
class ProductImagesUpdatePostgresIntegrationTest extends ProductImagesUpdateIntegrationTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductCatalogRepositoryTestPostgres.container();

    @Autowired JdbcTemplate jdbc;

    @BeforeAll
    @AfterAll
    static void verifySharedDatabase(@Autowired JdbcTemplate jdbc) {
        ProductEditPostgresAssertions.assertCleanDatabase(jdbc);
    }

    @AfterEach
    void cleanPrices() {
        tx.executeWithoutResult(status -> jdbc.update("delete from product.product_price where product_id in (?, ?)", ID, ID + 1));
    }
}
