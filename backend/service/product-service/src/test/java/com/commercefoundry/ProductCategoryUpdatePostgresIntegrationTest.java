package com.commercefoundry;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductCatalogRepositoryTestPostgres;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Production engine and schema execute the inherited CAS and transaction contracts. */
@ResourceLock(ProductCatalogRepositoryTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate"})
class ProductCategoryUpdatePostgresIntegrationTest extends ProductCategoryUpdateIntegrationTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductCatalogRepositoryTestPostgres.container();
}
