package com.commercefoundry.domainlayer.storetheme;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.StoreThemeRepositoryAdapter;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.entity.StoreThemeEntity;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemePublicationRepository;
import com.commercefoundry.domainlayer.storetheme.adapter.out.persistence.repository.StoreThemeRepository;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeErrorCode;
import com.commercefoundry.domainlayer.storetheme.application.exception.StoreThemeException;
import com.commercefoundry.domainlayer.storetheme.domain.model.StoreThemeTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.StorefrontConfigTestPostgres;
import java.time.Instant;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(StorefrontConfigTestPostgres.RESOURCE_LOCK)
@EnabledWithDockerOrOnCi
@EntityScan(basePackageClasses = StoreThemeEntity.class)
@EnableJpaRepositories(basePackageClasses = StoreThemeRepository.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=operations",
    "spring.sql.init.mode=never", "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
@Import(StoreThemeRepositoryAdapter.class)
class StoreThemePostgresTest {
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = StorefrontConfigTestPostgres.instance();
    private static final Instant NOW = Instant.parse("2026-09-01T00:00:00Z");

    @Autowired StoreThemeRepositoryAdapter adapter;
    @Autowired StoreThemeRepository themes;
    @Autowired StoreThemePublicationRepository publications;
    @Autowired PlatformTransactionManager transactions;

    @BeforeAll
    @AfterAll
    static void verifySharedDatabaseIsEmpty(@Autowired JdbcTemplate jdbc) {
        StorefrontConfigTestPostgres.assertEmpty(jdbc);
    }

    @BeforeEach
    @AfterEach
    void clear() {
        themes.deleteAllInBatch();
        publications.deleteAllInBatch();
    }

    @Test
    void concurrentCreationAndPublicationEachHaveOneWinner() throws Exception {
        var neutral = StoreThemeTokens.resolve("neutral", null, null);
        var navy = StoreThemeTokens.resolve("navy", null, null);
        race(() -> adapter.saveDraft(null, neutral), () -> adapter.saveDraft(null, navy));
        assertThat(themes.count()).isEqualTo(1);
        assertThat(adapter.published()).isEmpty();

        race(() -> adapter.publish(0, 1001, NOW), () -> adapter.publish(0, 1002, NOW));
        assertThat(publications.count()).isEqualTo(1);
        assertThat(adapter.detail().version()).isEqualTo(1L);
        var publication = adapter.published().orElseThrow();
        assertThat(publication.tokens()).isEqualTo(adapter.detail().draft());
        assertThat(publication.publishedBy()).isIn(1001L, 1002L);
    }

    @Test
    void restoreCannotUseARevisionNewerThanItsDraftSnapshot() {
        adapter.saveDraft(null, StoreThemeTokens.resolve("neutral", null, null));
        adapter.publish(0, 1001, NOW);
        adapter.saveDraft(1L, StoreThemeTokens.resolve("navy", null, null));

        try (var executor = Executors.newSingleThreadExecutor()) {
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                assertThat(adapter.detail().publishedRevision()).isEqualTo(1L);
                var publish = executor.submit(() -> adapter.publish(2, 1002, NOW));
                assertThat(publish).succeedsWithin(10, TimeUnit.SECONDS);
                status.setRollbackOnly();
                assertThatThrownBy(() -> adapter.restore(2, 2)).isInstanceOfSatisfying(StoreThemeException.class,
                    exception -> assertThat(exception.getErrorCode()).isEqualTo(StoreThemeErrorCode.REVISION_NOT_FOUND));
            });
        }
        assertThat(adapter.detail().publishedRevision()).isEqualTo(2L);
    }

    private static void race(Runnable first, Runnable second) throws Exception {
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var calls = Arrays.stream(new Runnable[]{first, second}).map(operation -> executor.submit((Callable<String>) () -> {
                ready.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                try {
                    operation.run();
                    return "saved";
                } catch (StoreThemeException exception) {
                    assertThat(exception.getErrorCode()).isEqualTo(StoreThemeErrorCode.CONFLICT);
                    return "conflict";
                }
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(calls.get(0).get(15, TimeUnit.SECONDS)).isIn("saved", "conflict")
                .isNotEqualTo(calls.get(1).get(15, TimeUnit.SECONDS));
        }
    }
}
