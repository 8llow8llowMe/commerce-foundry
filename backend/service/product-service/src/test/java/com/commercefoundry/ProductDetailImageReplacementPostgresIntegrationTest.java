package com.commercefoundry;

import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.ProductCatalogRepositoryTestPostgres;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 운영과 같은 엔진 · 스키마에서 저장 · 버전 경합 계약을 돌린다. */
@ResourceLock(ProductCatalogRepositoryTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@TestPropertySource(properties = {"spring.jpa.hibernate.ddl-auto=validate"})
class ProductDetailImageReplacementPostgresIntegrationTest extends ProductDetailImageReplacementIntegrationTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = ProductCatalogRepositoryTestPostgres.container();
}
