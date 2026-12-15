package com.commercefoundry.domainlayer.pagedocument;

import static com.commercefoundry.support.PageDocumentTestPostgres.DELETED_PRODUCT;
import static com.commercefoundry.support.PageDocumentTestPostgres.DISAPPEARING_PRODUCT;
import static com.commercefoundry.support.PageDocumentTestPostgres.LOOK;
import static com.commercefoundry.support.PageDocumentTestPostgres.PRODUCT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.look.adapter.out.persistence.entity.LookEntity;
import com.commercefoundry.domainlayer.look.adapter.out.persistence.repository.LookRepository;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.entity.ProductEntity;
import com.commercefoundry.domainlayer.product.adapter.out.persistence.repository.ProductRepository;
import com.commercefoundry.domainlayer.product.domain.model.SaleStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.PageDocumentTestPostgres;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@ActiveProfiles("test")
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(PageDocumentTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PageDocumentPostgresTest {
    private static final String SLUG = "winter-2026";
    private static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final long AUTHOR = 11L;

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PageDocumentTestPostgres.container();

    @Autowired PageDocumentUseCase pages;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProductRepository products;
    @Autowired LookRepository looks;
    @Autowired PlatformTransactionManager transactionManager;

    @BeforeAll
    @AfterAll
    static void verifyNoCommittedFixtures(@Autowired JdbcTemplate jdbc) {
        PageDocumentTestPostgres.assertNoCommittedFixtures(jdbc);
    }

    @AfterEach
    void cleanCommittedFixtures() {
        PageDocumentTestPostgres.cleanCommittedFixtures(jdbc);
    }

    @Test
    void createsUniqueSlugAndReadsImmutableVersions() {
        String original = "  " + EMPTY + "\n";
        var first = pages.create(SLUG, "이전 제목", original, AUTHOR);
        var second = pages.append(SLUG, 1, "새 제목", EMPTY, AUTHOR + 1);
        assertThat(second.pageId()).isEqualTo(first.pageId());
        assertThat(second.version()).isEqualTo(2);
        assertThat(second.authoredBy()).isEqualTo(AUTHOR + 1);
        assertThat(first.createdAt()).isNotNull();
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThat(pages.findVersion(SLUG, 2)).contains(second);
        assertThat(pages.findVersion(SLUG, 3)).isEmpty();
        assertThat(pages.findVersion("absent", 1)).isEmpty();
        failsWith(() -> pages.create(SLUG, "중복", EMPTY, AUTHOR), Reason.SLUG_CONFLICT);
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThat(pages.findVersion(SLUG, 2)).contains(second);
    }

    @Test
    void rejectsInvalidAndMissingReferencesBeforeAnyWriteAndAcceptsHiddenReferences() {
        products.saveAndFlush(product(PRODUCT, null));
        products.saveAndFlush(product(DELETED_PRODUCT, Instant.parse("2026-01-01T00:00:00Z")));
        looks.saveAndFlush(LookEntity.builder().id(LOOK).title("합성 룩").imageUrl("https://example.com/look.png").visible(false).build());

        failsWith(() -> pages.create(SLUG, "초안", EMPTY, 0), Reason.AUTHOR);
        failsWith(() -> pages.create(SLUG, "<script>", EMPTY, AUTHOR), Reason.TITLE);
        String markup = EMPTY.replace("[]", """
            [{"type":"text","desktopSpan":12,"mobileSpan":12,"runs":[{"text":"<script>","marks":[]}]}]
            """);
        failsWith(() -> pages.create(SLUG, "초안", markup, AUTHOR), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> pages.create(SLUG, "초안", reference("product", PRODUCT + 100), AUTHOR), Reason.PRODUCT_REFERENCE);
        failsWith(() -> pages.create(SLUG, "초안", reference("product", DELETED_PRODUCT), AUTHOR), Reason.PRODUCT_REFERENCE);
        failsWith(() -> pages.create(SLUG, "초안", reference("look", LOOK + 100), AUTHOR), Reason.LOOK_REFERENCE);
        assertThat(jdbc.queryForObject("select count(*) from product.page_document", Integer.class)).isZero();

        var first = pages.create(SLUG, "초안", reference("product", PRODUCT), AUTHOR);
        var second = pages.append(SLUG, 1, "룩 초안", reference("look", LOOK), AUTHOR);
        failsWith(() -> pages.append(SLUG, 2, "없는 룩", reference("look", LOOK + 100), AUTHOR), Reason.LOOK_REFERENCE);
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThat(pages.findVersion(SLUG, 2)).contains(second);
        assertThat(pages.findVersion(SLUG, 3)).isEmpty();
    }

    @Test
    void failedVersionInsertRollsBackCreateAndAppend() {
        var first = pages.create(SLUG, "원본", EMPTY, AUTHOR);
        jdbc.execute("alter table product.page_document_version add constraint reject_test_author check (authored_by <> 99)");
        try {
            assertThatThrownBy(() -> pages.create("discarded", "실패", EMPTY, 99)).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> pages.append(SLUG, 1, "실패", EMPTY, 99)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("select count(*) from product.page_document", Integer.class)).isOne();
            assertThat(pages.findVersion(SLUG, 1)).contains(first);
            assertThat(pages.findVersion(SLUG, 2)).isEmpty();
        } finally {
            jdbc.execute("alter table product.page_document_version drop constraint reject_test_author");
        }
        assertThat(pages.append(SLUG, 1, "재시도", EMPTY, AUTHOR).version()).isEqualTo(2);
    }

    @Test
    void simultaneousEditsWithTheSameExpectedVersionKeepOneNewSnapshot() throws Exception {
        var original = pages.create(SLUG, "원본", EMPTY, AUTHOR);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var alpha = workers.submit(() -> appendWhenReleased(ready, start, "Alpha"));
            var beta = workers.submit(() -> appendWhenReleased(ready, start, "Beta"));
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                assertThat(List.of(alpha.get(10, TimeUnit.SECONDS), beta.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
                assertThat(pages.findVersion(SLUG, 1)).contains(original);
                assertThat(pages.findVersion(SLUG, 2)).hasValueSatisfying(version ->
                    assertThat(version.title()).isIn("Alpha", "Beta"));
                assertThat(pages.findVersion(SLUG, 3)).isEmpty();
            } finally {
                start.countDown();
            }
        }
    }

    @Test
    void competingLockIsReportedAsVersionConflict() {
        var first = pages.create(SLUG, "원본", EMPTY, AUTHOR);
        var outer = new TransactionTemplate(transactionManager);
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(status -> {
            jdbc.queryForObject("select id from product.page_document where slug = ? for update", Long.class, SLUG);
            failsWith(() -> independent.execute(inner -> pages.append(SLUG, 1, "경합", EMPTY, AUTHOR)), Reason.VERSION_CONFLICT);
        });
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThat(pages.findVersion(SLUG, 2)).isEmpty();
        assertThat(pages.append(SLUG, 1, "재시도", EMPTY, AUTHOR).version()).isEqualTo(2);
    }

    @Test
    void publicationAndRestorationRejectTheSamePageLockAndKeepThePreviousRecord() {
        var first = pages.create(SLUG, "원본", EMPTY, AUTHOR);
        var publication = pages.publish(first.pageId(), 1, AUTHOR);
        pages.append(SLUG, 1, "새 초안", EMPTY, AUTHOR);
        var outer = new TransactionTemplate(transactionManager);
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(status -> {
            jdbc.queryForObject("select id from product.page_document where id = ? for update", Long.class, first.pageId());
            failsWith(() -> independent.execute(inner -> pages.publish(first.pageId(), 2, AUTHOR)), Reason.VERSION_CONFLICT);
            failsWith(() -> independent.execute(inner -> pages.restorePublication(first.pageId(), 1, 2, AUTHOR)), Reason.VERSION_CONFLICT);
        });
        assertThat(pages.latest(first.pageId()).version().version()).isEqualTo(2);
        assertThat(pages.publicationHistory(first.pageId(), 0, 20).getContent()).containsExactly(publication);
    }

    @Test
    void newPublicationAndRestorationRevalidateTheStoredReferences() {
        products.saveAndFlush(product(DISAPPEARING_PRODUCT, null));
        var first = pages.create(SLUG, "원본", reference("product", DISAPPEARING_PRODUCT), AUTHOR);
        var publication = pages.publish(first.pageId(), 1, AUTHOR);
        pages.append(SLUG, 1, "새 초안", reference("product", DISAPPEARING_PRODUCT), AUTHOR);
        jdbc.update("update product.product set deleted_at = current_timestamp where id = ?", DISAPPEARING_PRODUCT);
        failsWith(() -> pages.publish(first.pageId(), 2, AUTHOR), Reason.PRODUCT_REFERENCE);
        failsWith(() -> pages.restorePublication(first.pageId(), 1, 2, AUTHOR), Reason.PRODUCT_REFERENCE);
        assertThat(pages.latest(first.pageId()).version().version()).isEqualTo(2);
        assertThat(pages.publicationHistory(first.pageId(), 0, 20).getContent()).containsExactly(publication);
    }

    @Test
    void failedRestoreVersionInsertKeepsLatestDraftAndPublication() {
        var first = pages.create(SLUG, "원본", EMPTY, AUTHOR);
        var publication = pages.publish(first.pageId(), 1, AUTHOR);
        var second = pages.append(SLUG, 1, "새 초안", EMPTY, AUTHOR);
        jdbc.execute("alter table product.page_document_version add constraint reject_restore_author check (authored_by <> 99)");
        try {
            assertThatThrownBy(() -> pages.restorePublication(first.pageId(), 1, 2, 99))
                .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(pages.latest(first.pageId()).version()).isEqualTo(second);
            assertThat(pages.findVersion(SLUG, 3)).isEmpty();
            assertThat(pages.publicationHistory(first.pageId(), 0, 20).getContent()).containsExactly(publication);
        } finally {
            jdbc.execute("alter table product.page_document_version drop constraint reject_restore_author");
        }
    }

    @Test
    void exactUtf8LimitRoundTripsAndDatabaseRejectsAnOversizedRow() {
        String text = """
            {"schemaVersion":1,"blocks":[{"type":"text","desktopSpan":12,"mobileSpan":12,"runs":[{"text":"한글","marks":[]}]}]}
            """;
        String exact = text + " ".repeat(65536 - text.getBytes(StandardCharsets.UTF_8).length);
        var first = pages.create(SLUG, "최대 크기", exact, AUTHOR);
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThatThrownBy(() -> jdbc.update("""
            insert into product.page_document_version
                (page_id, version_number, authored_by, created_at, document_json, schema_version, title)
            values (?, 2, ?, current_timestamp, ?, 1, '합성 문서')
            """, first.pageId(), AUTHOR, exact + " ")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(pages.findVersion(SLUG, 2)).isEmpty();
    }

    @Test
    void appendRefreshesAParentTransactionThatAlreadyReadTheRoot() {
        var first = pages.create(SLUG, "첫 번째", EMPTY, AUTHOR);
        var outer = new TransactionTemplate(transactionManager);
        var independent = new TransactionTemplate(transactionManager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        outer.executeWithoutResult(status -> {
            assertThat(pages.findVersion(SLUG, 1)).contains(first);
            var second = independent.execute(inner -> pages.append(SLUG, 1, "두 번째", EMPTY, AUTHOR));
            assertThat(second.version()).isEqualTo(2);
            assertThat(pages.append(SLUG, 2, "세 번째", EMPTY, AUTHOR).version()).isEqualTo(3);
        });
        assertThat(pages.findVersion(SLUG, 1)).contains(first);
        assertThat(pages.findVersion(SLUG, 3)).hasValueSatisfying(version -> assertThat(version.title()).isEqualTo("세 번째"));
    }

    private boolean appendWhenReleased(CountDownLatch ready, CountDownLatch start, String title) throws InterruptedException {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            pages.append(SLUG, 1, title, EMPTY, AUTHOR);
            return true;
        } catch (PageDocumentException exception) {
            assertThat(exception.reason()).isEqualTo(Reason.VERSION_CONFLICT);
            return false;
        }
    }

    private static ProductEntity product(long id, Instant deletedAt) {
        return ProductEntity.builder().id(id).categoryId(1L).name("합성 상품").visible(false)
            .deletedAt(deletedAt).saleStatus(SaleStatus.STOP_SELLING).salePriceAmount(1000).salePriceCurrency(CurrencyCode.KRW).build();
    }

    private static String reference(String type, long id) {
        return """
            {"schemaVersion":1,"blocks":[{"type":"%s","desktopSpan":6,"mobileSpan":12,"%sId":"%d"}]}
            """.formatted(type, type, id);
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
