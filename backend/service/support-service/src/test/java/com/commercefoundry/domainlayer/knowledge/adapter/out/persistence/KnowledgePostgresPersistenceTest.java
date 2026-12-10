package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.commercefoundry.domainlayer.knowledge.application.command.KnowledgeContentCommand;
import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeErrorCode;
import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeException;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeStatus;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.OptimisticLockingFailureException;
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

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void archivedDraftRejectsAnInFlightEditAndKeepsThePublishedFaqReadable() throws Exception {
        assertThat(TestTransaction.isActive()).isFalse();
        var initialContent = faqContent("게시된 안내");
        var initial = processor.createAdmin(KnowledgeType.FAQ, KnowledgeLocale.KO, initialContent);
        long documentId = initial.document().id();
        var approved = processor.approveAdmin(documentId, 1, initial.revision().version(), 99, NOW);
        var published = processor.publishAdmin(documentId, 1, approved.revision().version(), initial.document().version(), NOW);
        var draft = processor.createDraftAdmin(documentId, published.document().version(), faqContent("작성 중인 안내"));
        long documentVersion = draft.document().version();
        var editedContent = faqContent("저장된 초안 안내");
        var edited = processor.editAdmin(documentId, 2, draft.revision().version(), editedContent);
        assertThat(edited.revision().content().body()).isEqualTo(editedContent.body());
        long editVersion = edited.revision().version();
        assertThat(editVersion).isGreaterThan(draft.revision().version());

        assertThatThrownBy(() -> processor.archiveAdmin(documentId, 2, draft.revision().version(), documentVersion))
            .isInstanceOfSatisfying(KnowledgeException.class, failure ->
                assertThat(failure.getErrorCode()).isEqualTo(KnowledgeErrorCode.CONCURRENTLY_CHANGED));
        assertThatThrownBy(() -> processor.publishAdmin(documentId, 2, editVersion, documentVersion, NOW))
            .isInstanceOfSatisfying(KnowledgeException.class, failure ->
                assertThat(failure.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_TRANSITION));
        assertThat(processor.getAdmin(documentId)).isEqualTo(edited);
        assertPublishedFaq(published.revision(), draft.revision().revisionNumber(), initialContent.body());

        var editReadyToSave = new CompletableFuture<Void>();
        var archiveCommitted = new CompletableFuture<Void>();
        doAnswer(call -> {
            KnowledgeRevision revision = call.getArgument(0);
            if (revision.id() == edited.revision().id() && revision.status() == KnowledgeStatus.DRAFT) {
                // 편집이 같은 버전을 읽고 검사를 마친 뒤 보관 트랜잭션이 먼저 커밋하도록 한다.
                editReadyToSave.complete(null);
                archiveCommitted.get(10, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(adapter).saveRevision(any());

        try (var executor = Executors.newSingleThreadExecutor()) {
            var edit = CompletableFuture.runAsync(() ->
                assertThatThrownBy(() -> processor.editAdmin(documentId, 2, editVersion, faqContent("경합으로 거절될 안내")))
                    .isInstanceOfSatisfying(KnowledgeException.class, failure -> {
                        assertThat(failure.getErrorCode()).isEqualTo(KnowledgeErrorCode.CONCURRENTLY_CHANGED);
                        assertThat(failure).hasCauseInstanceOf(OptimisticLockingFailureException.class);
                    }), executor);
            edit.whenComplete((ignored, failure) -> {
                if (failure != null) {
                    editReadyToSave.completeExceptionally(failure);
                }
            });
            try {
                editReadyToSave.get(10, TimeUnit.SECONDS);
                processor.archiveAdmin(documentId, 2, editVersion, documentVersion);
            } finally {
                archiveCommitted.complete(null);
            }
            edit.get(10, TimeUnit.SECONDS);
        }

        var archived = processor.getAdmin(documentId);
        assertThat(archived.document()).isEqualTo(draft.document());
        assertThat(archived.revision().status()).isEqualTo(KnowledgeStatus.ARCHIVED);
        assertThat(archived.revision().content()).isEqualTo(edited.revision().content());
        assertThat(archived.revision().version()).isGreaterThan(editVersion);
        processor.archiveAdmin(documentId, 2, editVersion, documentVersion);
        assertThat(processor.getAdmin(documentId)).isEqualTo(archived);
        assertThat(load(documentId, 1)).isEqualTo(published.revision());
        assertPublishedFaq(published.revision(), draft.revision().revisionNumber(), initialContent.body());
    }

    private static KnowledgeContentCommand faqContent(String body) {
        return new KnowledgeContentCommand("소재 안내", body, KnowledgeCategory.MATERIAL, NOW, null);
    }

    private void assertPublishedFaq(KnowledgeRevision published, int unpublishedNumber, String expectedBody) {
        var locale = KnowledgeLocale.KO;
        long documentId = published.documentId();
        int number = published.revisionNumber();
        String question = published.content().title();
        assertThat(processor.exactFaq(question, locale, NOW)).contains(new KnowledgeFaqEvidence(documentId, number, question));
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var publishedBody = tx.execute(status -> processor.lockCurrentFaqBody(documentId, number, locale, clock));
        var unpublishedBody = tx.execute(status -> processor.lockCurrentFaqBody(documentId, unpublishedNumber, locale, clock));
        assertThat(publishedBody).contains(expectedBody);
        assertThat(unpublishedBody).isEmpty();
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
