package com.commercefoundry.domainlayer.payment;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentApprovalOutcomeAdapter;
import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.custom.PaymentApprovalOutcomeCustomRepositoryImpl;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, PaymentApprovalOutcomeAdapter.class,
    PaymentApprovalOutcomeCustomRepositoryImpl.class})
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=payment",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
class PaymentApprovalOutcomePostgresTest extends PaymentApprovalOutcomeQueryContract {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/payment-schema.sql");
}
