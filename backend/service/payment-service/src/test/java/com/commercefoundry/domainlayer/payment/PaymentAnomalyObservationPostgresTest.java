package com.commercefoundry.domainlayer.payment;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.PaymentAnomalyObservationAdapter;
import com.commercefoundry.global.config.PaymentServiceFeaturesConfig;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(PaymentObservationTestPostgres.RESOURCE_LOCK)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({QuerydslConfigurer.class, PaymentServiceFeaturesConfig.class, PaymentAnomalyObservationAdapter.class})
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.default_schema=payment",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.cloud.discovery.enabled=false",
    "eureka.client.enabled=false"
})
class PaymentAnomalyObservationPostgresTest extends PaymentAnomalyObservationQueryContract {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PaymentObservationTestPostgres.instance();

    @BeforeAll
    static void checkBeforeClass(@Autowired DataSource dataSource) {
        PaymentObservationTestPostgres.assertEmpty(dataSource);
    }

    @AfterAll
    static void checkAfterClass(@Autowired DataSource dataSource) {
        PaymentObservationTestPostgres.assertEmpty(dataSource);
    }
}
