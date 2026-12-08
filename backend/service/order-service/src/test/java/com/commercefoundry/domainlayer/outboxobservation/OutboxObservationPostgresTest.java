package com.commercefoundry.domainlayer.outboxobservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.outboxobservation.adapter.in.internal.dto.response.OutboxObservationResponse;
import com.commercefoundry.domainlayer.outboxobservation.adapter.in.internal.presenter.OutboxObservationInternalPresenter;
import com.commercefoundry.domainlayer.outboxobservation.adapter.out.persistence.OutboxObservationRepositoryAdapter;
import com.commercefoundry.domainlayer.outboxobservation.application.exception.OutboxObservationErrorCode;
import com.commercefoundry.domainlayer.outboxobservation.application.exception.OutboxObservationException;
import com.commercefoundry.domainlayer.outboxobservation.application.port.in.OutboxObservationInternalUseCase;
import com.commercefoundry.domainlayer.outboxobservation.application.service.OutboxObservationInternalFacade;
import com.commercefoundry.domainlayer.outboxobservation.application.service.processor.OutboxObservationProcessor;
import com.commercefoundry.global.config.OrderServiceFeaturesConfig;
import com.commercefoundry.global.messaging.OutboxEntity;
import com.commercefoundry.global.messaging.OutboxRepository;
import com.commercefoundry.persistence.config.QuerydslConfigurer;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import jakarta.persistence.EntityManagerFactory;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.sql.DataSource;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@ExtendWith(OutputCaptureExtension.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.properties.hibernate.default_schema=orders", "spring.jpa.hibernate.ddl-auto=validate",
    "spring.jpa.properties.hibernate.generate_statistics=true",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false", "commerce.messaging.enabled=false",
    // Bound the blocked query even if the application-side deadline regresses.
    "spring.datasource.hikari.connection-init-sql=SET lock_timeout = '5s'"
})
@Sql(statements = "delete from orders.outbox", executionPhase = Sql.ExecutionPhase.AFTER_TEST_METHOD,
    config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
@Import({OrderServiceFeaturesConfig.class, QuerydslConfigurer.class, OutboxObservationRepositoryAdapter.class,
    OutboxObservationProcessor.class, OutboxObservationInternalFacade.class, OutboxObservationInternalPresenter.class,
    OutboxObservationPostgresTest.FixedClock.class})
class OutboxObservationPostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/order-schema.sql");

    private static final Instant CUTOFF = Instant.parse("2026-12-08T01:02:03.123456Z");
    private static final Instant OLDEST = CUTOFF.minusSeconds(60);

    @Autowired private OutboxObservationInternalUseCase useCase;
    @Autowired private OutboxRepository repository;
    @Autowired private EntityManagerFactory entityManagerFactory;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private DataSource dataSource;

    @Test
    void usesOneStatementForCountAndEarliestWithAnInclusiveMicrosecondCutoff() {
        assertObservation(0, null);
        insert(1L, "order", CUTOFF.plusNanos(1_000), null);
        assertObservation(0, null);

        insert(2L, "order", CUTOFF, null);
        insert(3L, "cart", OLDEST, null);
        insert(4L, "order", OLDEST.minusSeconds(1), CUTOFF);

        var statistics = entityManagerFactory.unwrap(SessionFactoryImplementor.class).getStatistics();
        statistics.clear();
        assertObservation(2, OLDEST);
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1L);
    }

    @Test
    void readsCommittedSnapshotWhileTheRelayPublicationIsUncommitted() {
        insert(1L, "order", OLDEST, null);
        insert(2L, "order", CUTOFF, null);

        var observerTransaction = new TransactionTemplate(transactionManager);
        observerTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);

        var relayTransaction = new TransactionTemplate(transactionManager);
        relayTransaction.executeWithoutResult(status -> {
            assertThat(repository.markPublished(1L, CUTOFF)).isEqualTo(1);
            // The suspended relay transaction still holds the write lock on a different connection.
            observerTransaction.executeWithoutResult(observer -> assertObservation(2, OLDEST));
        });
        assertObservation(1, CUTOFF);

        relayTransaction.executeWithoutResult(status -> assertThat(repository.markPublished(2L, CUTOFF)).isEqualTo(1));
        assertObservation(0, null);
    }

    @Test
    @Timeout(10)
    void reportsAnUnavailableSourceIfPostgresBlocksTheReadAndRecoversAfterward(CapturedOutput output) throws SQLException {
        insert(1L, "order", OLDEST, null);

        try (var blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (var statement = blocker.createStatement()) {
                statement.execute("lock table orders.outbox in access exclusive mode");
                assertThatThrownBy(useCase::observeReady).isInstanceOfSatisfying(OutboxObservationException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(OutboxObservationErrorCode.OBSERVATION_UNAVAILABLE));
                assertThat(output.getAll()).contains("SQLState: 57014").doesNotContain("SQLState: 55P03");
            } finally {
                blocker.rollback();
            }
        }
        assertObservation(1, OLDEST);
    }

    private void assertObservation(long count, Instant oldest) {
        assertThat(useCase.observeReady()).isEqualTo(new OutboxObservationResponse(CUTOFF, count, oldest));
    }

    private void insert(long id, String aggregateType, Instant availableAt, Instant publishedAt) {
        repository.saveAndFlush(OutboxEntity.builder().id(id).aggregateType(aggregateType).aggregateId("synthetic")
            .eventType("synthetic-event").schemaVersion(1).payload("{}").availableAt(availableAt).publishedAt(publishedAt).build());
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(CUTOFF.plusNanos(999), ZoneOffset.UTC);
        }
    }
}
