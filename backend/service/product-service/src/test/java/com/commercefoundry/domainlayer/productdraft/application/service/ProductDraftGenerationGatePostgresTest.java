package com.commercefoundry.domainlayer.productdraft.application.service;

import com.commercefoundry.domainlayer.productdraft.ProductDraftTestPostgres;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.datasource.hikari.data-source-properties.connectTimeout=5",
    "spring.datasource.hikari.data-source-properties.socketTimeout=10",
    "spring.datasource.hikari.data-source-properties.options=-c statement_timeout=10000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@EnabledWithDockerOrOnCi
@ResourceLock(ProductDraftTestPostgres.RESOURCE_LOCK)
@Execution(ExecutionMode.SAME_THREAD)
class ProductDraftGenerationGatePostgresTest extends ProductDraftGenerationGatePersistenceTestSupport {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductDraftTestPostgres.container();

    @BeforeAll
    @AfterAll
    static void verifyNoCommittedFixtures(@Autowired JdbcTemplate jdbc) {
        ProductDraftTestPostgres.assertNoCommittedFixtures(jdbc);
    }

    @AfterEach
    void cleanCommittedFixtures(@Autowired JdbcTemplate jdbc, @Autowired PlatformTransactionManager transactionManager) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            ProductDraftTestPostgres.cleanCommittedDrafts(jdbc);
            jdbc.update("delete from product.product_draft_generation_gate where id = ?", 1);
        });
        ProductDraftTestPostgres.assertNoCommittedFixtures(jdbc);
    }
}
