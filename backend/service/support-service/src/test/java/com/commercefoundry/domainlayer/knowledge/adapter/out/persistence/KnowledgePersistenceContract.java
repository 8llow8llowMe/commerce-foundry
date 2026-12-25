package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.repository.KnowledgeDocumentRepository;
import com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.repository.KnowledgeRevisionRepository;
import com.commercefoundry.domainlayer.knowledge.application.command.KnowledgeSearchCommand;
import com.commercefoundry.domainlayer.knowledge.application.info.KnowledgeSearchInfo;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqKeyword;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeSearchCriteria;
import com.commercefoundry.domainlayer.knowledge.application.command.KnowledgeContentCommand;
import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeErrorCode;
import com.commercefoundry.domainlayer.knowledge.application.exception.KnowledgeException;
import com.commercefoundry.domainlayer.knowledge.application.mapper.KnowledgeMapperImpl;
import com.commercefoundry.domainlayer.knowledge.application.port.out.KnowledgeRepositoryPort;
import com.commercefoundry.domainlayer.knowledge.application.service.processor.KnowledgeProcessor;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeDocument;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeRevision;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeStatus;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.commercefoundry.global.config.SupportServiceFeaturesConfig;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** H2와 PostgreSQL이 같은 계약을 실행한다. 테스트 자체는 트랜잭션 밖이며 Processor 또는 tx가 커밋·롤백한다. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SupportServiceFeaturesConfig.class, KnowledgeRepositoryAdapter.class, KnowledgeMapperImpl.class,
    KnowledgeProcessor.class, KnowledgePersistenceContract.IdConfig.class})
abstract class KnowledgePersistenceContract {

    static final Instant NOW = Instant.parse("2026-11-02T00:00:00Z");
    @Autowired KnowledgeProcessor processor;
    @Autowired KnowledgeRepositoryPort port;
    @Autowired KnowledgeDocumentRepository documents;
    @Autowired KnowledgeRevisionRepository revisions;
    @Autowired PlatformTransactionManager transactionManager;
    @MockitoSpyBean KnowledgeRepositoryAdapter adapter;
    TransactionTemplate tx;

    @TestConfiguration
    static class IdConfig {
        @Bean SnowflakeIdGenerator knowledgeIds() {
            return new SnowflakeIdGenerator(1, 1);
        }
    }

    @BeforeEach
    void clean() {
        tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            revisions.deleteAllInBatch();
            documents.deleteAllInBatch();
        });
    }

    @AfterEach
    void clearSpy() {
        reset(adapter);
    }

    static KnowledgeRevision.Content content(Instant from, Instant to) {
        return new KnowledgeRevision.Content("배송 안내", "상품 배송 정책입니다.", KnowledgeCategory.SHIPPING, from, to);
    }

    KnowledgeRevision approved(KnowledgeLocale locale) {
        KnowledgeRevision draft = processor.create(KnowledgeType.FAQ, locale, content(NOW, NOW.plusSeconds(60)));
        return processor.approve(draft.documentId(), 1, draft.version(), 99, NOW);
    }

    KnowledgeRevision load(long documentId, int number) {
        return tx.execute(status -> port.findRevision(documentId, number).orElseThrow());
    }

    KnowledgeDocument document(long id) {
        return tx.execute(status -> port.findDocument(id).orElseThrow());
    }

    @Test
    void draftPreservesPublishedAndReplacementArchivesOldRevision() {
        KnowledgeRevision first = approved(KnowledgeLocale.KO);
        processor.publish(first.documentId(), 1, NOW);
        KnowledgeRevision draft = processor.createDraft(first.documentId(), content(NOW, null));
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 10)).extracting(KnowledgeRevision::revisionNumber).containsExactly(1);
        assertThat(document(first.documentId()).latestRevision()).isEqualTo(2);
        processor.approve(first.documentId(), 2, draft.version(), 99, NOW);
        processor.publish(first.documentId(), 2, NOW);
        assertThat(load(first.documentId(), 1).status()).isEqualTo(KnowledgeStatus.ARCHIVED);
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 10)).extracting(KnowledgeRevision::revisionNumber).containsExactly(2);
        assertThatThrownBy(() -> processor.publish(first.documentId(), 1, NOW)).isInstanceOf(KnowledgeException.class);
    }

    @Test
    void publicationIsIdempotentAndCurrentArchiveClearsPointer() {
        KnowledgeRevision draft = approved(KnowledgeLocale.KO);
        KnowledgeRevision published = processor.publish(draft.documentId(), 1, NOW);
        KnowledgeDocument current = document(draft.documentId());
        assertThat(processor.publish(draft.documentId(), 1, NOW)).isEqualTo(published);
        assertThat(document(draft.documentId()).version()).isEqualTo(current.version());
        processor.archive(draft.documentId(), 1);
        assertThat(document(draft.documentId()).publishedRevision()).isNull();
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 10)).isEmpty();
        assertThatThrownBy(() -> processor.publish(draft.documentId(), 1, NOW)).isInstanceOf(KnowledgeException.class);
    }

    @Test
    void publishedQueryRequiresExactLocaleCurrentPointerAndPeriodAndHonorsLimit() {
        for (KnowledgeLocale locale : List.of(KnowledgeLocale.KO, KnowledgeLocale.KO, KnowledgeLocale.EN)) {
            KnowledgeRevision approved = approved(locale);
            processor.publish(approved.documentId(), 1, NOW);
        }
        approved(KnowledgeLocale.EN); // 승인만 받은 문서는 검색되지 않는다.
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 1)).hasSize(1);
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 100)).hasSize(2);
        assertThat(processor.published(KnowledgeLocale.EN, NOW, 100)).hasSize(1);
        assertThat(processor.published(KnowledgeLocale.EN, NOW.minusSeconds(1), 100)).isEmpty();
        assertThat(processor.published(KnowledgeLocale.EN, NOW.plusSeconds(60), 100)).isEmpty();
        assertThatThrownBy(() -> processor.published(KnowledgeLocale.KO, NOW, 101)).isInstanceOf(KnowledgeException.class);
    }

    @Test
    void futurePublicationAndOldApprovalAreRejected() {
        KnowledgeRevision future = processor.create(KnowledgeType.POLICY, KnowledgeLocale.KO, content(NOW.plusSeconds(1), null));
        processor.approve(future.documentId(), 1, future.version(), 99, NOW);
        assertThatThrownBy(() -> processor.publish(future.documentId(), 1, NOW)).isInstanceOf(KnowledgeException.class);
        KnowledgeRevision first = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        processor.createDraft(first.documentId(), content(NOW, null));
        processor.approve(first.documentId(), 1, first.version(), 99, NOW); // 과거 승인본은 허용하되 게시 금지.
        assertThatThrownBy(() -> processor.publish(first.documentId(), 1, NOW)).isInstanceOf(KnowledgeException.class);
        assertThat(document(first.documentId()).publishedRevision()).isNull();
    }

    @Test
    void staleEditVersionAndActualStaleMergeBecomeConflict() {
        KnowledgeRevision draft = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        processor.edit(draft.documentId(), 1, draft.version(),
            new KnowledgeRevision.Content("수정된 배송 안내", "본문도 수정했습니다.", KnowledgeCategory.SHIPPING, NOW, null));
        assertThatThrownBy(() -> processor.approve(draft.documentId(), 1, draft.version(), 99, NOW))
            .isInstanceOfSatisfying(KnowledgeException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(KnowledgeErrorCode.CONCURRENTLY_CHANGED));
        assertThatThrownBy(() -> tx.execute(status -> port.saveRevision(draft.edit(content(NOW, null)))))
            .isInstanceOfSatisfying(KnowledgeException.class, failure -> assertThat(failure.getErrorCode()).isEqualTo(KnowledgeErrorCode.CONCURRENTLY_CHANGED));
    }

    @Test
    void replacementFailureRollsBackPointerAndBothRevisionStates() {
        KnowledgeRevision first = approved(KnowledgeLocale.KO);
        processor.publish(first.documentId(), 1, NOW);
        KnowledgeRevision second = processor.createDraft(first.documentId(), content(NOW, null));
        processor.approve(first.documentId(), 2, second.version(), 99, NOW);
        KnowledgeDocument before = document(first.documentId());
        AtomicBoolean oldArchiveFlushed = new AtomicBoolean();
        doAnswer(call -> {
            KnowledgeRevision revision = call.getArgument(0);
            if (revision.status() == KnowledgeStatus.ARCHIVED) {
                Object saved = call.callRealMethod();
                oldArchiveFlushed.set(true);
                return saved;
            }
            if (revision.status() == KnowledgeStatus.PUBLISHED && revision.revisionNumber() == 2) {
                throw new IllegalStateException("테스트용 신규 게시본 저장 실패");
            }
            return call.callRealMethod();
        }).when(adapter).saveRevision(any());
        assertThatThrownBy(() -> processor.publish(first.documentId(), 2, NOW)).isInstanceOf(KnowledgeException.class);
        assertThat(oldArchiveFlushed).isTrue();
        assertThat(document(first.documentId())).isEqualTo(before);
        assertThat(load(first.documentId(), 1).status()).isEqualTo(KnowledgeStatus.PUBLISHED);
        assertThat(load(first.documentId(), 2).status()).isEqualTo(KnowledgeStatus.APPROVED);
    }

    @Test
    void twoTransactionsReadingSameRootVersionHaveOnePublicationWinner() throws Exception {
        KnowledgeRevision approved = approved(KnowledgeLocale.KO);
        CyclicBarrier bothRead = new CyclicBarrier(2);
        doAnswer(call -> {
            Object snapshot = call.callRealMethod();
            bothRead.await(10, TimeUnit.SECONDS);
            return snapshot;
        }).when(adapter).findDocument(anyLong());
        doAnswer(call -> {
            Object snapshot = call.callRealMethod();
            bothRead.await(10, TimeUnit.SECONDS);
            return snapshot;
        }).when(adapter).findRevision(anyLong(), anyInt());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> publishOutcome(approved.documentId()));
            var second = executor.submit(() -> publishOutcome(approved.documentId()));
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("PUBLISHED", "CONCURRENTLY_CHANGED");
        } finally {
            reset(adapter);
        }
        assertThat(document(approved.documentId()).publishedRevision()).isEqualTo(1);
        assertThat(processor.published(KnowledgeLocale.KO, NOW, 100)).hasSize(1);
    }

    private String publishOutcome(long id) {
        try {
            processor.publish(id, 1, NOW);
            return "PUBLISHED";
        } catch (KnowledgeException exception) {
            return exception.getErrorCode().name();
        }
    }

    /** H2 이름 접미사는 운영의 정확한 제약 이름 판정에 포함하지 않는다. PostgreSQL만 업무 충돌로 번역한다. */
    Class<? extends RuntimeException> uniqueViolationType() {
        return DataIntegrityViolationException.class;
    }

    @Test
    void uniqueDocumentRevisionConstraintIsEnforced() {
        KnowledgeRevision existing = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        assertThatThrownBy(() -> tx.execute(status -> port.saveRevision(KnowledgeRevision.draft(existing.id() + 1, existing.documentId(), 1, existing.content()))))
            .isInstanceOf(uniqueViolationType());
    }

    @Test
    void adminProjectionUsesLatestRevisionAndIdenticalCountFilters() {
        KnowledgeRevision first = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        processor.create(KnowledgeType.POLICY, KnowledgeLocale.KO, content(NOW, null));
        processor.create(KnowledgeType.FAQ, KnowledgeLocale.EN, content(NOW, null));
        KnowledgeRevision last = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        var next = processor.createDraftAdmin(first.documentId(), document(first.documentId()).version(), adminContent("Latest title"));
        var page = processor.listAdmin(KnowledgeType.FAQ, KnowledgeLocale.KO, 0, 1);
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getTotalPages()).isEqualTo(2);
        assertThat(page.getContent()).singleElement().satisfies(row -> assertThat(row.documentId()).isEqualTo(last.documentId()));
        var second = processor.listAdmin(KnowledgeType.FAQ, KnowledgeLocale.KO, 1, 1).getContent().getFirst();
        assertThat(second.documentId()).isEqualTo(first.documentId());
        assertThat(second.latestRevision()).isEqualTo(2);
        assertThat(second.title()).isEqualTo("Latest title");
        assertThat(second.documentVersion()).isEqualTo(next.document().version());
        assertThat(second.revisionVersion()).isEqualTo(next.revision().version());
        assertThat(processor.listAdmin(null, null, 0, 100).getTotalElements()).isEqualTo(4);
        assertThat(processor.listAdmin(null, KnowledgeLocale.KO, 0, 1).getTotalElements()).isEqualTo(3);
        assertThat(processor.listAdmin(KnowledgeType.POLICY, null, 0, 1).getTotalElements()).isEqualTo(1);
    }

    @Test
    void strictAdminGuardsRootAndRevisionVersionsAndKeepsRetryIdempotence() {
        KnowledgeRevision first = approved(KnowledgeLocale.KO);
        KnowledgeDocument root = document(first.documentId());
        assertConflict(() -> processor.publishAdmin(root.id(), 1, first.version(), root.version() + 1, NOW));
        assertConflict(() -> processor.publishAdmin(root.id(), 1, first.version() + 1, root.version(), NOW));
        assertThat(load(root.id(), 1).status()).isEqualTo(KnowledgeStatus.APPROVED);
        var published = processor.publishAdmin(root.id(), 1, first.version(), root.version(), NOW);
        assertThat(processor.publishAdmin(root.id(), 1, -100L, -100L, NOW)).isEqualTo(published);
        assertConflict(() -> processor.archiveAdmin(root.id(), 1, published.revision().version(), root.version()));
        assertConflict(() -> processor.archiveAdmin(root.id(), 1, -100L, published.document().version()));
        processor.archiveAdmin(root.id(), 1, published.revision().version(), published.document().version());
        processor.archiveAdmin(root.id(), 1, -100L, -100L);
        assertThat(document(root.id()).publishedRevision()).isNull();
        assertThat(load(root.id(), 1).status()).isEqualTo(KnowledgeStatus.ARCHIVED);
    }

    @Test
    void strictNewDraftRetryConflictsAndOldDraftCannotBeEditedOrApproved() {
        var created = processor.createAdmin(KnowledgeType.POLICY, KnowledgeLocale.KO, adminContent("Initial title"));
        var next = processor.createDraftAdmin(created.document().id(), created.document().version(), adminContent("Second title"));
        assertConflict(() -> processor.createDraftAdmin(created.document().id(), created.document().version(), adminContent("Retry")));
        assertThatThrownBy(() -> processor.editAdmin(created.document().id(), 1, created.revision().version(), adminContent("Old edit")))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_TRANSITION));
        assertThatThrownBy(() -> processor.approveAdmin(created.document().id(), 1, created.revision().version(), 99, NOW))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_TRANSITION));
        var edited = processor.editAdmin(created.document().id(), 2, next.revision().version(), adminContent("Edited"));
        assertConflict(() -> processor.approveAdmin(created.document().id(), 2, next.revision().version(), 99, NOW));
        var approved = processor.approveAdmin(created.document().id(), 2, edited.revision().version(), 99, NOW);
        assertThat(approved.revision().approvedBy()).isEqualTo(99);
        assertThat(processor.getAdmin(created.document().id()).revision()).isEqualTo(approved.revision());
    }

    @Test
    void rawAdminContentIsValidatedInsideProcessorAndNotFoundIsPreserved() {
        assertThatThrownBy(() -> processor.createAdmin(KnowledgeType.FAQ, KnowledgeLocale.KO,
            new KnowledgeContentCommand(" ", "body", KnowledgeCategory.SHIPPING, NOW, null)))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_INPUT));
        assertThatThrownBy(() -> processor.getAdmin(1))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.NOT_FOUND));
        assertThat(processor.listAdmin(null, null, 0, 20).getTotalElements()).isZero();
    }

    @Test
    void searchAddsTitleAndBodyWeightsPerDistinctTokenThenOrdersAndLimitsInDatabase() {
        var title = publishSearch("Shipping shipping", "unrelated", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        var body = publishSearch("unrelated", "Shipping shipping", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        var both = publishSearch("Shipping Refund", "shipping refund", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        var newestTie = publishSearch("Shipping", "unrelated", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        publishSearch("unrelated", "unrelated", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        var ranked = search("SHIPPING shipping refund", KnowledgeLocale.EN, null, 20, NOW);
        assertThat(ranked).extracting(KnowledgeSearchInfo::documentId)
            .containsExactly(both.documentId(), newestTie.documentId(), title.documentId(), body.documentId());
        assertThat(ranked).extracting(KnowledgeSearchInfo::score).containsExactly(8, 3, 3, 1);
        assertThat(search("shipping refund", KnowledgeLocale.EN, null, 1, NOW)).containsExactly(ranked.getFirst());
        assertThat(ranked.getFirst()).satisfies(row -> {
            assertThat(row.revisionId()).isEqualTo(both.id());
            assertThat(row.revisionNumber()).isEqualTo(1);
            assertThat(row.title()).isEqualTo("Shipping Refund");
            assertThat(row.body()).isEqualTo("shipping refund");
            assertThat(row.type()).isEqualTo(KnowledgeType.FAQ);
            assertThat(row.locale()).isEqualTo(KnowledgeLocale.EN);
            assertThat(row.category()).isEqualTo(KnowledgeCategory.SHIPPING);
            assertThat(row.validFrom()).isEqualTo(NOW);
            assertThat(row.validTo()).isNull();
        });
    }

    @Test
    void searchFiltersExactLocaleAndOptionalCategoryBeforeTopNWithoutFallback() {
        var wanted = publishSearch("query", "unrelated", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, null);
        publishSearch("query", "query", KnowledgeLocale.KO, KnowledgeCategory.OTHER, null);
        publishSearch("query", "query", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null);
        assertThat(search("query", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, 1, NOW))
            .extracting(KnowledgeSearchInfo::documentId).containsExactly(wanted.documentId());
        assertThat(search("query", KnowledgeLocale.EN, KnowledgeCategory.SIZE, 20, NOW)).isEmpty();
        assertThat(search("absent", KnowledgeLocale.KO, null, 20, NOW)).isEmpty();
        processor.archive(wanted.documentId(), 1);
        assertThat(search("query", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, 20, NOW)).isEmpty();
        assertThat(search("query", KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, 20, NOW)).hasSize(1);
    }

    @Test
    void searchUsesOnlyCurrentPublishedApprovedRevisionAndExactValidityWindow() {
        var first = publishSearch("query", "original", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, NOW.plusSeconds(60));
        var second = processor.createDraft(first.documentId(),
            new KnowledgeRevision.Content("draft only", "query", KnowledgeCategory.SHIPPING, NOW, null));
        var approvalOnly = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO,
            new KnowledgeRevision.Content("query", "unpublished", KnowledgeCategory.SHIPPING, NOW, null));
        processor.approve(approvalOnly.documentId(), 1, approvalOnly.version(), 99, NOW);
        assertThat(search("query", KnowledgeLocale.KO, null, 20, NOW)).singleElement().satisfies(row -> {
            assertThat(row.revisionNumber()).isEqualTo(1);
            assertThat(row.body()).isEqualTo("original");
        });
        assertThat(search("query", KnowledgeLocale.KO, null, 20, NOW.minusSeconds(1))).isEmpty();
        assertThat(search("query", KnowledgeLocale.KO, null, 20, NOW.plusSeconds(60))).isEmpty();
        processor.approve(first.documentId(), 2, second.version(), 99, NOW);
        processor.publish(first.documentId(), 2, NOW);
        assertThat(search("query", KnowledgeLocale.KO, null, 20, NOW.plusSeconds(3600)))
            .extracting(KnowledgeSearchInfo::revisionNumber).containsExactly(2);
        assertThat(search("original", KnowledgeLocale.KO, null, 20, NOW)).isEmpty();
        processor.archive(first.documentId(), 2);
        assertThat(search("query", KnowledgeLocale.KO, null, 20, NOW)).isEmpty();
    }

    @Test
    void searchEscapesLiteralLikeWildcardsAndEscapeCharacterInActualQueryDsl() {
        var literal = publishSearch("literal %_! marker", "literal", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        publishSearch("literal abc marker", "other", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        for (String token : List.of("%", "_", "!", "%_!")) {
            var criteria = new KnowledgeSearchCriteria(List.of(token), KnowledgeLocale.EN, null, 20);
            var result = tx.execute(status -> port.search(criteria, NOW));
            assertThat(result).singleElement().satisfies(row -> {
                assertThat(row.documentId()).isEqualTo(literal.documentId());
                assertThat(row.score()).isEqualTo(3);
            });
        }
    }

    @Test
    void customerFaqListExposesOnlyCurrentPublishedFaqOfExactLocaleInIdOrderWithMatchingCount() {
        var first = publishSearch("size q", "size a", KnowledgeLocale.KO, KnowledgeCategory.SIZE, null);
        var second = publishSearch("ship q", "ship a", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, NOW.plusSeconds(60));
        publishSearch("english", "english", KnowledgeLocale.EN, KnowledgeCategory.SIZE, null);
        var policy = processor.create(KnowledgeType.POLICY, KnowledgeLocale.KO, content(NOW, null));
        processor.approve(policy.documentId(), 1, policy.version(), 99, NOW);
        processor.publish(policy.documentId(), 1, NOW);
        var template = processor.create(KnowledgeType.TEMPLATE, KnowledgeLocale.KO, content(NOW, null));
        processor.approve(template.documentId(), 1, template.version(), 99, NOW);
        processor.publish(template.documentId(), 1, NOW);
        var approvedOnly = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));
        processor.approve(approvedOnly.documentId(), 1, approvedOnly.version(), 99, NOW);
        processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content(NOW, null));

        var all = processor.listPublishedFaqs(KnowledgeLocale.KO, null, null, 0, 20, NOW);
        assertThat(all.getContent()).extracting(row -> row.documentId()).containsExactly(first.documentId(), second.documentId());
        assertThat(all.getTotalElements()).isEqualTo(2);
        assertThat(all.getContent().getFirst()).satisfies(row -> {
            assertThat(row.revisionNumber()).isEqualTo(1);
            assertThat(row.category()).isEqualTo(KnowledgeCategory.SIZE);
            assertThat(row.question()).isEqualTo("size q");
            assertThat(row.answer()).isEqualTo("size a");
        });
        var paged = processor.listPublishedFaqs(KnowledgeLocale.KO, null, null, 1, 1, NOW);
        assertThat(paged.getContent()).extracting(row -> row.documentId()).containsExactly(second.documentId());
        assertThat(paged.getTotalElements()).isEqualTo(2);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, KnowledgeCategory.SIZE, null, 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactly(first.documentId());
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, KnowledgeCategory.SHIPPING, null, 0, 20, NOW)).isEmpty();
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, null, 0, 20, NOW.plusSeconds(60)).getContent())
            .extracting(row -> row.documentId()).containsExactly(first.documentId());
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, null, 0, 20, NOW.minusSeconds(1))).isEmpty();
    }

    @Test
    void customerFaqListKeepsPublishedRevisionUntilReplacementAndDropsArchived() {
        var first = publishSearch("old q", "old a", KnowledgeLocale.EN, KnowledgeCategory.MATERIAL, null);
        var draft = processor.createDraft(first.documentId(),
            new KnowledgeRevision.Content("new q", "new a", KnowledgeCategory.MATERIAL, NOW, null));
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, null, 0, 20, NOW).getContent())
            .singleElement().satisfies(row -> assertThat(row.answer()).isEqualTo("old a"));
        processor.approve(first.documentId(), 2, draft.version(), 99, NOW);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, null, 0, 20, NOW).getContent())
            .singleElement().satisfies(row -> assertThat(row.revisionNumber()).isEqualTo(1));
        processor.publish(first.documentId(), 2, NOW);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, null, 0, 20, NOW).getContent())
            .singleElement().satisfies(row -> {
                assertThat(row.revisionNumber()).isEqualTo(2);
                assertThat(row.answer()).isEqualTo("new a");
            });
        processor.archive(first.documentId(), 2);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, null, 0, 20, NOW)).isEmpty();
    }

    @Test
    void customerFaqListRejectsOutOfRangePagingAsInvalidInput() {
        for (int[] paging : new int[][] {{-1, 20}, {0, 0}, {0, 101}}) {
            assertThatThrownBy(() -> processor.listPublishedFaqs(KnowledgeLocale.KO, null, null, paging[0], paging[1], NOW))
                .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_INPUT));
        }
        assertThatThrownBy(() -> processor.listPublishedFaqs(null, null, null, 0, 20, NOW))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_INPUT));
    }

    @Test
    void customerFaqKeywordRequiresEveryTokenInQuestionOrAnswer() {
        var both = publishSearch("배송 기간", "Shipping 은 3일 걸립니다", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, null);
        var crossed = publishSearch("SHIPPING fee", "배송 비용 안내", KnowledgeLocale.KO, KnowledgeCategory.OTHER, null);
        publishSearch("배송 조회", "운송장 번호", KnowledgeLocale.KO, KnowledgeCategory.SHIPPING, null);
        publishSearch("shipping only", "abroad", KnowledgeLocale.KO, KnowledgeCategory.OTHER, null);

        for (String keyword : List.of("배송 shipping", "SHIPPING,배송", "ｓｈｉｐｐｉｎｇ 배송 배송", " 배 shipp ")) {
            var result = processor.listPublishedFaqs(KnowledgeLocale.KO, null, keyword, 0, 20, NOW);
            assertThat(result.getContent()).extracting(row -> row.documentId())
                .containsExactlyInAnyOrder(both.documentId(), crossed.documentId());
            assertThat(result.getTotalElements()).isEqualTo(2);
        }
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, KnowledgeCategory.OTHER, "배송 shipping", 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactly(crossed.documentId());
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, "배송 shipping 없는말", 0, 20, NOW)).isEmpty();
    }

    @Test
    void customerFaqKeywordOrdersByQuestionTokenCountThenIdAcrossPages() {
        var none = publishSearch("other", "alpha beta", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var one = publishSearch("alpha alpha alpha", "beta beta", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var two = publishSearch("beta alpha", "none", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var oneLater = publishSearch("beta", "alpha", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var twoLater = publishSearch("alpha beta", "alpha beta", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        publishSearch("alpha", "missing the other word", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var expected = List.of(two.documentId(), twoLater.documentId(), one.documentId(), oneLater.documentId(), none.documentId());

        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, "alpha beta", 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactlyElementsOf(expected);
        List<Long> paged = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            var result = processor.listPublishedFaqs(KnowledgeLocale.EN, null, "alpha beta", page, 2, NOW);
            assertThat(result.getTotalElements()).isEqualTo(5);
            result.forEach(row -> paged.add(row.documentId()));
        }
        assertThat(paged).containsExactlyElementsOf(expected);
        var beyond = processor.listPublishedFaqs(KnowledgeLocale.EN, null, "alpha beta", 3, 2, NOW);
        assertThat(beyond.getContent()).isEmpty();
        assertThat(beyond.getTotalElements()).isEqualTo(5);
    }

    @Test
    void customerFaqKeywordKeepsExposureConditions() {
        var visible = publishSearch("target q", "target a", KnowledgeLocale.KO, KnowledgeCategory.SIZE, null);
        publishSearch("target expired", "target", KnowledgeLocale.KO, KnowledgeCategory.SIZE, NOW.plusSeconds(60));
        publishSearch("target english", "target", KnowledgeLocale.EN, KnowledgeCategory.SIZE, null);
        var content = new KnowledgeRevision.Content("target hidden", "target", KnowledgeCategory.SIZE, NOW, null);
        for (KnowledgeType type : List.of(KnowledgeType.POLICY, KnowledgeType.TEMPLATE)) {
            var other = processor.create(type, KnowledgeLocale.KO, content);
            processor.approve(other.documentId(), 1, other.version(), 99, NOW);
            processor.publish(other.documentId(), 1, NOW);
        }
        processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content);
        var approvedOnly = processor.create(KnowledgeType.FAQ, KnowledgeLocale.KO, content);
        processor.approve(approvedOnly.documentId(), 1, approvedOnly.version(), 99, NOW);
        processor.createDraft(visible.documentId(),
            new KnowledgeRevision.Content("draftword", "draftword", KnowledgeCategory.SIZE, NOW, null));

        var result = processor.listPublishedFaqs(KnowledgeLocale.KO, null, "target", 0, 20, NOW.plusSeconds(60));
        assertThat(result.getContent()).extracting(row -> row.documentId()).containsExactly(visible.documentId());
        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, "draftword", 0, 20, NOW)).isEmpty();
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, "target", 0, 20, NOW.minusSeconds(1))).isEmpty();
    }

    @Test
    void customerFaqKeywordTreatsWildcardsAsSeparatorsAndEscapesThemInActualQueryDsl() {
        var literal = publishSearch("literal %_! marker", "literal", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var plain = publishSearch("literal abc marker", "other", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, "lit%marker", 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactly(literal.documentId(), plain.documentId());
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, "a_c", 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactly(plain.documentId());
        for (String token : List.of("%", "_", "!", "%_!")) {
            var result = tx.execute(status ->
                port.findPublishedFaqs(KnowledgeLocale.EN, null, new KnowledgeFaqKeyword(List.of(token)), NOW, 0, 20));
            assertThat(result.getContent()).extracting(row -> row.documentId()).containsExactly(literal.documentId());
        }
    }

    @Test
    void customerFaqKeywordWithoutLetterOrDigitIsEmptyWithoutQueryAndBlankIsPlainList() {
        var second = publishSearch("other", "other", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        var first = publishSearch("a b", "c", KnowledgeLocale.EN, KnowledgeCategory.OTHER, null);
        for (String blank : new String[] {null, "", " \t\n", "\u3000"}) {
            assertThat(processor.listPublishedFaqs(KnowledgeLocale.EN, null, blank, 0, 20, NOW).getContent())
                .extracting(row -> row.documentId()).containsExactly(second.documentId(), first.documentId());
        }
        clearInvocations(adapter);
        var symbols = processor.listPublishedFaqs(KnowledgeLocale.EN, null, "!!!", 0, 20, NOW);
        assertThat(symbols.getContent()).isEmpty();
        assertThat(symbols.getTotalElements()).isZero();
        verifyNoInteractions(adapter);
    }

    @Test
    void customerFaqKeywordAcceptsWorstCaseExpansionAndRejectsOverLimit() {
        // 괄호 문자는 NFKC 로 3자가 되며 저마다 다른 낱말이 된다 — 한 글자가 한 낱말인 최악의 경우다.
        String circled = IntStream.concat(IntStream.rangeClosed(0x3200, 0x321C), IntStream.rangeClosed(0x3220, 0x3243))
            .mapToObj(Character::toString).collect(Collectors.joining())
            + IntStream.rangeClosed(0x2474, 0x2487).mapToObj(Character::toString).collect(Collectors.joining())
            + IntStream.rangeClosed(0x249C, 0x24AA).mapToObj(Character::toString).collect(Collectors.joining());
        assertThat(circled).hasSize(100);
        assertThat(KnowledgeFaqKeyword.from(circled).tokens()).hasSize(100);
        var all = publishSearch("every", String.join(" ", KnowledgeFaqKeyword.from(circled).tokens()),
            KnowledgeLocale.KO, KnowledgeCategory.OTHER, null);
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, circled, 0, 20, NOW).getContent())
            .extracting(row -> row.documentId()).containsExactly(all.documentId());
        assertThat(processor.listPublishedFaqs(KnowledgeLocale.KO, null, "\uFDFA".repeat(100), 0, 20, NOW)).isEmpty();
        assertThatThrownBy(() -> processor.listPublishedFaqs(KnowledgeLocale.KO, null, "a".repeat(101), 0, 20, NOW))
            .isInstanceOfSatisfying(KnowledgeException.class, e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.INVALID_INPUT));
    }

    private KnowledgeRevision publishSearch(String title, String body, KnowledgeLocale locale, KnowledgeCategory category, Instant validTo) {
        var draft = processor.create(KnowledgeType.FAQ, locale, new KnowledgeRevision.Content(title, body, category, NOW, validTo));
        processor.approve(draft.documentId(), 1, draft.version(), 99, NOW);
        return processor.publish(draft.documentId(), 1, NOW);
    }

    private List<KnowledgeSearchInfo> search(String question, KnowledgeLocale locale, KnowledgeCategory category, int topN, Instant cutoff) {
        return processor.search(new KnowledgeSearchCommand(question, locale, category, topN), cutoff);
    }

    private KnowledgeContentCommand adminContent(String title) {
        return new KnowledgeContentCommand(title, "Admin knowledge body", KnowledgeCategory.SHIPPING, NOW, null);
    }

    private void assertConflict(Runnable work) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(KnowledgeException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(KnowledgeErrorCode.CONCURRENTLY_CHANGED));
    }
}
