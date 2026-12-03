package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeException;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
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
    void concurrentFaqReadersCanHoldTheSamePublishedDocumentLock() throws Exception {
        var approved = approved(KnowledgeLocale.KO);
        var published = processor.publish(approved.documentId(), approved.revisionNumber(), NOW);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstRead = executor.submit(() -> tx.execute(status -> {
                var document = port.lockPublishedDocument(published.documentId()).orElseThrow();
                locked.countDown();
                await(release);
                return document.publishedRevision();
            }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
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
