package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeException;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@DataJpaTest
@Testcontainers
@EnabledWithDockerOrOnCi
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
    "spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.properties.hibernate.default_schema=support",
    "spring.cloud.discovery.enabled=false", "eureka.client.enabled=false"
})
class KnowledgePostgresPersistenceTest extends KnowledgePersistenceContract {

    @Override
    Class<? extends RuntimeException> uniqueViolationType() {
        return KnowledgeException.class;
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentFaqReadersCanHoldTheSamePublishedDocumentLock() throws Exception {
        assertThat(TestTransaction.isActive()).isFalse();
        var approved = approved(KnowledgeLocale.KO);
        var published = processor.publish(approved.documentId(), approved.revisionNumber(), NOW);
        var locked = new CompletableFuture<Integer>();
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstRead = CompletableFuture.supplyAsync(() -> tx.execute(status -> {
                var document = port.lockPublishedDocument(published.documentId()).orElseThrow();
                locked.complete(document.publishedRevision());
                await(release);
                return document.publishedRevision();
            }), executor);
            firstRead.whenComplete((revision, failure) -> {
                if (failure != null) {
                    locked.completeExceptionally(failure);
                }
            });
            try {
                assertThat(locked.get(10, TimeUnit.SECONDS)).isEqualTo(published.revisionNumber());
                var secondRead = executor.submit(() -> tx.execute(status ->
                    port.lockPublishedDocument(published.documentId()).orElseThrow().publishedRevision()));
                assertThat(secondRead.get(5, TimeUnit.SECONDS)).isEqualTo(published.revisionNumber());
            } finally {
                release.countDown();
            }
            assertThat(firstRead.get(5, TimeUnit.SECONDS)).isEqualTo(published.revisionNumber());
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the second reader");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding the document lock", failure);
        }
    }

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine").withInitScript("ddl/support-schema.sql");
}
