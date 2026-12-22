package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.PageDocumentTestPostgres;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(PageDocumentTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PageDocumentAdminFlowTest {
    private static final String PAGES = "/api/v1/admin/pages";
    private static final String PUBLIC_PAGE = "/api/v1/pages/sample";
    private static final String DOCUMENT = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PageDocumentTestPostgres.container();

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PageDocumentUseCase versions;
    @Autowired PlatformTransactionManager transactions;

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
    void createsLoadsAndSavesANewSnapshotUsingTheJwtActor() throws Exception {
        String original = " " + DOCUMENT + "\n";
        var response = send(post(PAGES), JSON.writeValueAsString(Map.of(
            "slug", "sample", "title", "원본", "documentJson", original, "authoredBy", "99"
        )), MemberRole.OWNER);
        var created = data(response, 201);
        assertThat(created.get("pageId").isString()).isTrue();
        String pageId = created.get("pageId").stringValue();
        assertThat(response.getHeader(HttpHeaders.LOCATION)).isEqualTo(PAGES + "/" + pageId);
        assertThat(created.get("authoredBy").stringValue()).isEqualTo(Long.toString(TestTokens.MEMBER_ID));
        assertThat(created.get("schemaVersion").intValue()).isOne();
        assertThat(created.get("version").intValue()).isOne();
        assertThat(created.get("documentJson").stringValue()).isEqualTo(original);
        assertThat(Instant.parse(created.get("createdAt").stringValue())).isNotNull();
        assertThat(data(send(get(PAGES + "/" + pageId), null, MemberRole.ADMIN), 200)).isEqualTo(created);

        var updated = data(send(put(PAGES + "/" + pageId), saveBody(1, "편집본"), MemberRole.ADMIN), 200);
        assertThat(updated.get("slug").stringValue()).isEqualTo("sample");
        assertThat(updated.get("version").intValue()).isEqualTo(2);
        assertThat(updated.get("title").stringValue()).isEqualTo("편집본");
        assertThat(data(send(get(PAGES + "/" + pageId), null, MemberRole.ADMIN), 200)).isEqualTo(updated);

        error(send(put(PAGES + "/" + pageId), saveBody(1, "오래된 입력"), MemberRole.ADMIN), 409, "PAGE_DOCUMENT_021");
        assertThat(versions.findVersion("sample", 1)).hasValueSatisfying(version -> {
            assertThat(version.title()).isEqualTo("원본");
            assertThat(version.documentJson()).isEqualTo(original);
        });
        assertThat(versions.findVersion("sample", 3)).isEmpty();
    }

    @Test
    void limitsUnpublishedDraftAccessToCatalogManagers() throws Exception {
        String pageId = create();
        String url = PAGES + "/" + pageId;
        error(send(get(url), null, null), 401, "SECURITY_001");
        error(send(post(PAGES), createBody("unauthorized", DOCUMENT), null), 401, "SECURITY_001");
        error(send(put(url), saveBody(1, "익명"), null), 401, "SECURITY_001");
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF)) {
            error(send(get(url), null, role), 403, "SECURITY_005");
            error(send(post(PAGES), createBody("forbidden", DOCUMENT), role), 403, "SECURITY_005");
            error(send(put(url), saveBody(1, "권한 없음"), role), 403, "SECURITY_005");
        }
        for (MemberRole role : List.of(MemberRole.ADMIN, MemberRole.OWNER)) {
            assertThat(data(send(get(url), null, role), 200).get("version").intValue()).isOne();
        }
        assertThat(versions.findVersion("forbidden", 1)).isEmpty();
    }

    @Test
    void listsOnlyTheRequestedPageInVersionOrderAndKeepsPaginationTotals() throws Exception {
        var page = versions.create("page-one", "첫 제목", DOCUMENT, 701L);
        versions.append("page-one", 1, "둘째 제목", DOCUMENT, 702L);
        versions.append("page-one", 2, "셋째 제목", DOCUMENT, 703L);
        versions.create("page-two", "다른 페이지", DOCUMENT, 799L);
        String pageId = Long.toString(page.pageId());
        String url = PAGES + "/" + pageId + "/versions";

        var all = data(send(get(url), null, MemberRole.ADMIN), 200);
        assertThat(all.get("page").intValue()).isZero();
        assertThat(all.get("size").intValue()).isEqualTo(20);
        assertThat(all.get("totalElements").longValue()).isEqualTo(3);
        assertThat(all.get("totalPages").intValue()).isOne();
        assertThat(all.get("contents")).extracting(item -> item.get("version").intValue()).containsExactly(3, 2, 1);
        assertThat(all.get("contents")).allSatisfy(item -> {
            assertThat(item.get("pageId").stringValue()).isEqualTo(pageId);
            assertThat(item.has("documentJson")).isFalse();
            assertThat(item.get("schemaVersion").intValue()).isOne();
        });
        assertThat(all.at("/contents/0/authoredBy").stringValue()).isEqualTo("703");
        assertThat(all.at("/contents/0/title").stringValue()).isEqualTo("셋째 제목");
        assertThat(all.at("/contents/0/createdAt").stringValue()).isNotBlank();

        var first = historyPage(url, 0, 2);
        assertThat(first.get("contents")).extracting(item -> item.get("version").intValue()).containsExactly(3, 2);
        var last = historyPage(url, 1, 2);
        assertThat(last.at("/contents/0/version").intValue()).isOne();
        assertThat(last.get("contents").size()).isOne();
        assertThat(last.get("totalElements").longValue()).isEqualTo(3);
        assertThat(last.get("totalPages").intValue()).isEqualTo(2);
        var pastLast = historyPage(url, 2, 2);
        assertThat(pastLast.get("contents").isEmpty()).isTrue();
        assertThat(pastLast.get("totalElements").longValue()).isEqualTo(3);
        assertThat(pastLast.get("totalPages").intValue()).isEqualTo(2);
        var farPastLast = historyPage(url, Integer.MAX_VALUE, 100);
        assertThat(farPastLast.get("contents").isEmpty()).isTrue();
        assertThat(farPastLast.get("totalElements").longValue()).isEqualTo(3);
        assertThat(farPastLast.get("page").intValue()).isEqualTo(Integer.MAX_VALUE);
        assertThat(farPastLast.get("size").intValue()).isEqualTo(100);
    }

    @Test
    void returnsAnImmutableSnapshotOnlyForItsPageAndVersionNumber() throws Exception {
        String original = " " + DOCUMENT + "\n";
        var first = versions.create("page-one", "내 페이지 원본", original, 711L);
        var second = versions.create("page-two", "다른 페이지 원본", DOCUMENT, 712L);
        versions.append("page-two", 1, "다른 페이지 새 버전", DOCUMENT, 713L);
        String firstUrl = PAGES + "/" + first.pageId() + "/versions";
        String secondUrl = PAGES + "/" + second.pageId() + "/versions";

        error(send(get(firstUrl + "/2"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        assertThat(data(send(get(secondUrl + "/2"), null, MemberRole.ADMIN), 200).get("title").stringValue())
            .isEqualTo("다른 페이지 새 버전");
        versions.append("page-one", 1, "내 페이지 새 버전", DOCUMENT, 714L);
        var snapshot = data(send(get(firstUrl + "/1"), null, MemberRole.OWNER), 200);
        assertThat(snapshot.get("pageId").stringValue()).isEqualTo(Long.toString(first.pageId()));
        assertThat(snapshot.get("slug").stringValue()).isEqualTo("page-one");
        assertThat(snapshot.get("version").intValue()).isOne();
        assertThat(snapshot.get("title").stringValue()).isEqualTo(first.title());
        assertThat(snapshot.get("documentJson").stringValue()).isEqualTo(original);
        assertThat(snapshot.get("authoredBy").stringValue()).isEqualTo("711");
        assertThat(Instant.parse(snapshot.get("createdAt").stringValue())).isEqualTo(first.createdAt());
    }

    @Test
    void readsStoredLegacyPublicationEvenWhenRestorationRejectsItsSchema() throws Exception {
        // 국 · 영문 대체 텍스트를 가진 이미지가 있어도 조회는 원문 그대로이고, 닫힌 쓰기 게이트는 복원을 블록 검사 전에 105 로 거절한다
        String stored = " {\"schemaVersion\":2,\"blocks\":[{\"type\":\"image\",\"desktopSpan\":12,\"mobileSpan\":12,"
            + "\"assetId\":\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64\",\"decorative\":false,\"alt\":{\"ko\":\"한복 앞모습\",\"en\":\"Hanbok front\"}}]}\n";
        long pageId = 9007199254741011L;
        // 현행 초안 쓰기 규칙으로 만들 수 없는 저장 버전과 게시 기록을 재현한다.
        jdbc.update("insert into product.page_document (id, slug, latest_version) values (?, ?, 1)", pageId, "sample");
        jdbc.update("""
            insert into product.page_document_version (page_id, version_number, title, schema_version, document_json, authored_by, created_at)
            values (?, 1, 'Legacy', 2, ?, 702, now())
            """, pageId, stored);
        jdbc.update("""
            insert into product.page_document_publication (page_id, version_number, published_by, published_at)
            values (?, 1, 702, now())
            """, pageId);
        String url = PAGES + "/" + pageId;
        String history = url + "/publications";
        var draft = data(send(put(url), saveBody(1, "현재 스키마 초안"), MemberRole.ADMIN), 200);
        assertThat(draft.get("version").intValue()).isEqualTo(2);
        assertThat(data(send(get(url + "/versions"), null, MemberRole.ADMIN), 200).at("/contents/1/schemaVersion").intValue())
            .isEqualTo(2);
        var snapshot = data(send(get(url + "/versions/1"), null, MemberRole.ADMIN), 200);
        assertThat(snapshot.get("schemaVersion").intValue()).isEqualTo(2);
        assertThat(snapshot.get("documentJson").stringValue()).isEqualTo(stored);
        assertPublishedDocument(stored);
        var publications = historyPage(history, 0, 20);
        assertThat(publications.get("totalElements").intValue()).isOne();
        assertThat(publications.at("/contents/0/version").intValue()).isOne();

        error(send(post(history + "/1/restoration"), condition(2), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_105");

        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(draft);
        assertThat(data(send(get(url + "/versions/1"), null, MemberRole.ADMIN), 200)).isEqualTo(snapshot);
        error(send(get(url + "/versions/3"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        assertThat(historyPage(history, 0, 20)).isEqualTo(publications);
        assertPublishedDocument(stored);
    }

    @Test
    void protectsVersionMetadataAndDocumentBodyWithTheExistingCatalogAccess() throws Exception {
        String url = PAGES + "/" + create() + "/versions";
        for (String path : List.of(url, url + "/1")) {
            error(send(get(path), null, null), 401, "SECURITY_001");
            for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF)) {
                error(send(get(path), null, role), 403, "SECURITY_005");
            }
            for (MemberRole role : List.of(MemberRole.ADMIN, MemberRole.OWNER)) {
                assertThat(data(send(get(path), null, role), 200)).isNotNull();
            }
        }
    }

    @Test
    void rejectsInvalidVersionAndPageBoundariesUsingTheProductEnvelope() throws Exception {
        String url = PAGES + "/" + create() + "/versions";
        String missing = PAGES + "/9007199254741009/versions";
        error(send(get(missing), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        error(send(get(missing + "/1"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        error(send(get(PAGES + "/0/versions"), null, MemberRole.ADMIN), 400, "PAGE_DOCUMENT_109");
        error(send(get(url + "/0"), null, MemberRole.ADMIN), 400, "PAGE_DOCUMENT_111");
        error(send(get(url + "/2147483648"), null, MemberRole.ADMIN), 400, "PRODUCT_198");
        error(send(get(url).param("page", "-1"), null, MemberRole.ADMIN), 400, "PRODUCT_101");
        for (String size : List.of("0", "101")) {
            error(send(get(url).param("size", size), null, MemberRole.ADMIN), 400, "PRODUCT_102");
        }
        error(send(get(url).param("page", "invalid"), null, MemberRole.ADMIN), 400, "PRODUCT_198");
    }

    @Test
    void rejectsInvalidDocumentsAndReferencesWithoutCreatingOrSaving() throws Exception {
        error(send(post(PAGES), createBody("Bad/Slug", DOCUMENT), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_101");
        error(send(post(PAGES), createBody("invalid", DOCUMENT.replace("1", "2")), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_105");
        error(send(post(PAGES), createBody("invalid", "{\"schemaVersion\":1,\"schemaVersion\":1,\"blocks\":[]}"), MemberRole.ADMIN),
            400, "PAGE_DOCUMENT_104");
        String markup = """
            {"schemaVersion":1,"blocks":[{"type":"text","desktopSpan":12,"mobileSpan":12,"runs":[{"text":"<script>","marks":[]}]}]}
            """;
        error(send(post(PAGES), createBody("invalid", markup), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_104");
        String missingProduct = """
            {"schemaVersion":1,"blocks":[{"type":"product","desktopSpan":12,"mobileSpan":12,"productId":"9007199254741009"}]}
            """;
        error(send(post(PAGES), createBody("invalid", missingProduct), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_106");
        assertThat(jdbc.queryForObject("select count(*) from product.page_document", Integer.class)).isZero();

        String pageId = create();
        String url = PAGES + "/" + pageId;
        var conflicting = send(post(PAGES), createBody("sample", DOCUMENT), MemberRole.ADMIN);
        error(conflicting, 409, "PAGE_DOCUMENT_020");
        error(send(put(url), JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "유효 제목", "documentJson", markup)), MemberRole.ADMIN),
            400, "PAGE_DOCUMENT_104");
        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200).get("version").intValue()).isOne();
    }

    @Test
    void validatesTransportAndRespondsToMissingPage() throws Exception {
        String pageId = create();
        String url = PAGES + "/" + pageId;
        error(send(get(PAGES + "/0"), null, MemberRole.ADMIN), 400, "PAGE_DOCUMENT_109");
        error(send(get(PAGES + "/invalid"), null, MemberRole.ADMIN), 400, "PRODUCT_198");
        error(send(get(PAGES + "/9007199254741009"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        error(send(put(PAGES + "/9007199254741009"), saveBody(1, "없는 페이지"), MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        error(send(put(url), saveBody(0, "새 제목"), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_108");
        error(send(put(url), JSON.writeValueAsString(Map.of("title", "새 제목", "documentJson", DOCUMENT)), MemberRole.ADMIN),
            400, "PAGE_DOCUMENT_108");
        for (String invalid : List.of("1.5", "\"1\"", "2147483648")) {
            String body = saveBody(1, "새 제목").replace("\"expectedVersion\":1", "\"expectedVersion\":" + invalid);
            error(send(put(url), body, MemberRole.ADMIN), 400, "PRODUCT_100");
        }
        var objectDocument = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "새 제목",
            "documentJson", JSON.readTree(DOCUMENT)));
        error(send(put(url), objectDocument, MemberRole.ADMIN), 400, "PRODUCT_100");
        assertThat(versions.findVersion("sample", 2)).isEmpty();
    }

    @Test
    void competingSavesForTheSameVersionCommitOnlyOneSnapshot() throws Exception {
        String url = PAGES + "/" + create();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var alpha = workers.submit(() -> competingSave(url, "Alpha", ready, start));
            var beta = workers.submit(() -> competingSave(url, "Beta", ready, start));
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                var first = alpha.get(15, TimeUnit.SECONDS);
                var second = beta.get(15, TimeUnit.SECONDS);
                assertThat(List.of(first.getStatus(), second.getStatus())).containsExactlyInAnyOrder(200, 409);
                error(first.getStatus() == 409 ? first : second, 409, "PAGE_DOCUMENT_021");
                var winner = data(first.getStatus() == 200 ? first : second, 200);
                assertThat(winner.get("version").intValue()).isEqualTo(2);
                assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(winner);
                assertThat(versions.findVersion("sample", 3)).isEmpty();
            } finally {
                start.countDown();
            }
        }
    }

    @Test
    void returnsConflictWhileAnotherTransactionHoldsThePageLock() throws Exception {
        String pageId = create();
        String url = PAGES + "/" + pageId;
        try (var worker = Executors.newSingleThreadExecutor()) {
            var blocked = new TransactionTemplate(transactions).execute(status -> {
                jdbc.queryForObject("select id from product.page_document where id = ? for update", Long.class, Long.parseLong(pageId));
                try {
                    return worker.submit(() -> send(put(url), saveBody(1, "잠금 경합"), MemberRole.ADMIN)).get(5, TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(exception);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
                    throw new AssertionError(exception);
                }
            });
            error(blocked, 409, "PAGE_DOCUMENT_021");
        }
        assertThat(versions.findVersion("sample", 2)).isEmpty();
        assertThat(data(send(put(url), saveBody(1, "잠금 해제 뒤"), MemberRole.ADMIN), 200).get("version").intValue()).isEqualTo(2);
    }

    @Test
    void publishesLatestOnceAndRestoresAPublishedSnapshotWithoutChangingPublication() throws Exception {
        String raw = " " + DOCUMENT + "\n";
        var initial = data(send(post(PAGES), createBody("sample", raw), MemberRole.ADMIN), 201);
        String pageId = initial.get("pageId").stringValue();
        String url = PAGES + "/" + pageId;
        String history = url + "/publications";
        assertThat(data(send(get(history), null, MemberRole.ADMIN), 200).get("totalElements").intValue()).isZero();

        var published = data(send(post(url + "/publication"), condition(1), MemberRole.ADMIN), 200);
        assertThat(published.get("pageId").stringValue()).isEqualTo(pageId);
        assertThat(published.get("version").intValue()).isOne();
        assertThat(published.get("publishedBy").stringValue()).isEqualTo(Long.toString(TestTokens.MEMBER_ID));
        assertThat(Instant.parse(published.get("publishedAt").stringValue())).isNotNull();
        var owner = asOperator(MemberRole.OWNER, TestTokens.MEMBER_ID + 1);
        assertThat(data(send(post(url + "/publication").header(HttpHeaders.AUTHORIZATION, owner), condition(1), null), 200))
            .isEqualTo(published);

        assertThat(data(send(post(history + "/1/restoration"), condition(1), MemberRole.OWNER), 200))
            .isEqualTo(initial);
        data(send(put(url), saveBody(1, "미게시 두 번째"), MemberRole.ADMIN), 200);
        data(send(put(url), saveBody(2, "게시할 세 번째"), MemberRole.ADMIN), 200);
        error(send(post(url + "/publication"), condition(2), MemberRole.ADMIN), 409, "PAGE_DOCUMENT_021");
        var laterPublication = data(send(post(url + "/publication"), condition(3), MemberRole.OWNER), 200);
        assertThat(laterPublication.get("version").intValue()).isEqualTo(3);
        error(send(post(history + "/2/restoration"), condition(3), MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        error(send(post(history + "/1/restoration"), condition(2), MemberRole.ADMIN), 409, "PAGE_DOCUMENT_021");
        var restored = data(send(post(history + "/1/restoration").header(HttpHeaders.AUTHORIZATION, owner), condition(3), null), 200);
        assertThat(restored.get("version").intValue()).isEqualTo(4);
        assertThat(restored.get("authoredBy").stringValue()).isEqualTo(Long.toString(TestTokens.MEMBER_ID + 1));
        assertThat(restored.get("title").stringValue()).isEqualTo(initial.get("title").stringValue());
        assertThat(restored.get("documentJson").stringValue()).isEqualTo(raw);
        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(restored);
        assertThat(data(send(get(url + "/versions/1"), null, MemberRole.ADMIN), 200)).isEqualTo(initial);
        var newest = historyPage(history, 0, 1);
        assertThat(newest.get("totalElements").intValue()).isEqualTo(2);
        assertThat(newest.get("contents").get(0)).isEqualTo(laterPublication);
        assertThat(historyPage(history, 1, 1).get("contents").get(0)).isEqualTo(published);
        for (var beyond : List.of(historyPage(history, 2, 1), historyPage(history, Integer.MAX_VALUE, 2))) {
            assertThat(beyond.get("totalElements").intValue()).isEqualTo(2);
            assertThat(beyond.get("contents").size()).isZero();
        }
    }

    @Test
    void anonymousReadFollowsPublicationAcrossDraftSaveAndRestore() throws Exception {
        String firstDocument = " " + DOCUMENT + "\n";
        String secondDocument = """
            {"schemaVersion":1,"blocks":[{"type":"text","desktopSpan":12,"mobileSpan":12,
              "runs":[{"text":"합성 게시 내용","marks":["bold"]}]}]}
            """;
        var otherPage = versions.create("another-page", "다른 페이지", DOCUMENT, TestTokens.MEMBER_ID);
        versions.publish(otherPage.pageId(), 1, TestTokens.MEMBER_ID);

        assertPublicDocumentNotFound();
        var created = data(send(post(PAGES), createBody("sample", firstDocument), MemberRole.ADMIN), 201);
        String adminPage = PAGES + "/" + created.get("pageId").stringValue();
        assertPublicDocumentNotFound();
        data(send(post(adminPage + "/publication"), condition(1), MemberRole.ADMIN), 200);
        assertPublishedDocument(firstDocument);

        String editBody = JSON.writeValueAsString(Map.of(
            "expectedVersion", 1, "title", "두 번째 합성 제목", "documentJson", secondDocument
        ));
        data(send(put(adminPage), editBody, MemberRole.ADMIN), 200);
        assertPublishedDocument(firstDocument);
        data(send(post(adminPage + "/publication"), condition(2), MemberRole.ADMIN), 200);
        assertPublishedDocument(secondDocument);

        data(send(post(adminPage + "/publications/1/restoration"), condition(2), MemberRole.ADMIN), 200);
        assertPublishedDocument(secondDocument);
        data(send(post(adminPage + "/publication"), condition(3), MemberRole.ADMIN), 200);
        assertPublishedDocument(firstDocument);
        assertThat(data(send(get("/api/v1/pages/another-page"), null, null), 200))
            .isEqualTo(JSON.valueToTree(Map.of("documentJson", DOCUMENT)));
    }

    @Test
    void savesPublishesAndRestoresSpacersInSchemaOne() throws Exception {
        String url = PAGES + "/" + create();
        String styledSpacer = """
            {"schemaVersion":1,"blocks":[{"type":"spacer","desktopSpan":12,"mobileSpan":12,"size":"md","style":{"height":"8rem"}}]}
            """;
        String invalidEdit = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "간격", "documentJson", styledSpacer));
        error(send(put(url), invalidEdit, MemberRole.ADMIN), 400, "PAGE_DOCUMENT_104");

        String document = """
            {"schemaVersion":1,"blocks":[
              {"type":"spacer","desktopSpan":12,"mobileSpan":12,"size":"md"},
              {"type":"group","desktopSpan":6,"mobileSpan":12,"children":[
                {"type":"spacer","desktopSpan":12,"mobileSpan":6,"size":"lg"}]}]}
            """;
        String edit = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "간격", "documentJson", document));
        var saved = data(send(put(url), edit, MemberRole.ADMIN), 200);
        assertThat(saved.get("version").intValue()).isEqualTo(2);
        assertThat(saved.get("schemaVersion").intValue()).isOne();
        assertThat(saved.get("documentJson").stringValue()).isEqualTo(document);
        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(saved);
        assertThat(data(send(get(url + "/versions/2"), null, MemberRole.ADMIN), 200)).isEqualTo(saved);
        assertPublicDocumentNotFound();

        data(send(post(url + "/publication"), condition(2), MemberRole.ADMIN), 200);
        assertPublishedDocument(document);
        data(send(put(url), saveBody(2, "미게시 초안"), MemberRole.ADMIN), 200);
        var restored = data(send(post(url + "/publications/2/restoration"), condition(3), MemberRole.ADMIN), 200);
        assertThat(restored.get("version").intValue()).isEqualTo(4);
        assertThat(restored.get("documentJson").stringValue()).isEqualTo(document);
        assertPublishedDocument(document);
    }

    @ParameterizedTest
    @ValueSource(strings = {"hero", "story", "detail"})
    void savesPublishesAndRestoresLocalizedTextWithTheImageWriteGateClosed(String type) throws Exception {
        String url = PAGES + "/" + create();
        String body = "hero".equals(type) ? "" : ",\"body\":{\"ko\":\"첫 문단\\n두 번째 문단\",\"en\":\"First paragraph\\nSecond paragraph\"}";
        String document = """
            {"schemaVersion":1,"blocks":[{"type":"group","desktopSpan":12,"mobileSpan":12,"children":[
              {"type":"%s","desktopSpan":8,"mobileSpan":12,"title":{"ko":"겨울 이야기","en":"Winter story"}%s}]}]}
            """.formatted(type, body);
        String v2 = document.replace("\"schemaVersion\":1", "\"schemaVersion\":2");
        String v2Body = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "문서 제목", "documentJson", v2));
        error(send(put(url), v2Body, MemberRole.ADMIN), 400, "PAGE_DOCUMENT_105");

        String edit = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "문서 제목", "documentJson", document));
        var saved = data(send(put(url), edit, MemberRole.ADMIN), 200);
        assertThat(saved.get("version").intValue()).isEqualTo(2);
        assertThat(saved.get("schemaVersion").intValue()).isOne();
        assertThat(saved.get("documentJson").stringValue()).isEqualTo(document);
        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(saved);
        assertThat(data(send(get(url + "/versions/2"), null, MemberRole.ADMIN), 200)).isEqualTo(saved);

        assertPublicDocumentNotFound();
        data(send(post(url + "/publication"), condition(2), MemberRole.ADMIN), 200);
        assertPublishedDocument(document);
        data(send(put(url), saveBody(2, "미게시 초안"), MemberRole.ADMIN), 200);
        var restored = data(send(post(url + "/publications/2/restoration"), condition(3), MemberRole.ADMIN), 200);
        assertThat(restored.get("version").intValue()).isEqualTo(4);
        assertThat(restored.get("documentJson").stringValue()).isEqualTo(document);
        assertPublishedDocument(document);
    }

    @Test
    void rejectsInvalidPublicSlugsWithThePageEnvelope() throws Exception {
        for (String slug : List.of("UPPER", "two--parts", "a".repeat(81))) {
            var response = send(get("/api/v1/pages/{slug}", slug), null, null);
            error(response, 400, "PAGE_DOCUMENT_101");
            assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        }
    }

    @Test
    void checksPublicationRightsIdentifiersAndVersionInput() throws Exception {
        String url = PAGES + "/" + create();
        String publication = url + "/publication";
        String history = url + "/publications";
        String restore = history + "/1/restoration";
        error(send(get(history), null, null), 401, "SECURITY_001");
        error(send(post(publication), condition(1), null), 401, "SECURITY_001");
        error(send(post(restore), condition(1), null), 401, "SECURITY_001");
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF)) {
            error(send(get(history), null, role), 403, "SECURITY_005");
            error(send(post(publication), condition(1), role), 403, "SECURITY_005");
            error(send(post(restore), condition(1), role), 403, "SECURITY_005");
        }
        error(send(post(publication), "{}", MemberRole.ADMIN), 400, "PAGE_DOCUMENT_108");
        error(send(post(publication), "{\"expectedVersion\":\"1\"}", MemberRole.ADMIN), 400, "PRODUCT_100");
        error(send(post(history + "/0/restoration"), condition(1), MemberRole.ADMIN), 400, "PAGE_DOCUMENT_111");
        error(send(get(history).param("size", "101"), null, MemberRole.ADMIN), 400, "PRODUCT_102");
        error(send(get(PAGES + "/1/publications"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        assertThat(data(send(get(history), null, MemberRole.OWNER), 200).get("totalElements").intValue()).isZero();

        var other = versions.create("other", "다른 페이지", DOCUMENT, 77L);
        versions.publish(other.pageId(), 1, 77L);
        error(send(post(restore), condition(1), MemberRole.OWNER), 404, "PAGE_DOCUMENT_001");
        assertThat(versions.findVersion("sample", 2)).isEmpty();
    }

    @Test
    void catalogReadOnlyOperatorCannotPublishOrRestoreAnExistingSnapshot() throws Exception {
        String publishedDocument = " " + DOCUMENT + "\n";
        var created = data(send(post(PAGES), createBody("sample", publishedDocument), MemberRole.ADMIN), 201);
        String url = PAGES + "/" + created.get("pageId").stringValue();
        String history = url + "/publications";
        var firstPublication = data(send(post(url + "/publication"), condition(1), MemberRole.ADMIN), 200);
        var draft = data(send(put(url), saveBody(1, "미게시 초안"), MemberRole.ADMIN), 200);
        assertThat(draft.get("version").intValue()).isEqualTo(2);

        error(send(post(url + "/publication"), condition(2), MemberRole.MANAGER), 403, "SECURITY_005");
        error(send(post(history + "/1/restoration"), condition(2), MemberRole.MANAGER), 403, "SECURITY_005");

        assertThat(data(send(get(url), null, MemberRole.ADMIN), 200)).isEqualTo(draft);
        error(send(get(url + "/versions/3"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
        var publications = historyPage(history, 0, 20);
        assertThat(publications.get("totalElements").intValue()).isOne();
        assertThat(publications.at("/contents/0")).isEqualTo(firstPublication);
        assertPublishedDocument(publishedDocument);
    }

    @Test
    void concurrentFirstPublicationsKeepExactlyOneRecord() throws Exception {
        String url = PAGES + "/" + create();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> competingPublication(url, MemberRole.OWNER, ready, start));
            var second = workers.submit(() -> competingPublication(url, MemberRole.ADMIN, ready, start));
            try {
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                var responses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
                var records = data(send(get(url + "/publications"), null, MemberRole.ADMIN), 200).get("contents");
                assertThat(records.size()).isOne();
                assertThat(responses).anyMatch(response -> response.getStatus() == 200);
                for (var response : responses) {
                    if (response.getStatus() == 409) {
                        error(response, 409, "PAGE_DOCUMENT_021");
                    } else {
                        assertThat(data(response, 200)).isEqualTo(records.get(0));
                    }
                }
            } finally {
                start.countDown();
            }
        }
    }

    private MockHttpServletResponse competingPublication(String url, MemberRole role, CountDownLatch ready, CountDownLatch start)
        throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        return send(post(url + "/publication"), condition(1), role);
    }

    private static String asOperator(MemberRole role, long memberId) {
        return "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
    }

    private static String condition(int version) {
        return JSON.writeValueAsString(Map.of("expectedVersion", version));
    }

    @Test
    void auditsOnlyTheActorTargetAndOutcome() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var lines = new ListAppender<ILoggingEvent>();
        lines.start();
        logger.addAppender(lines);
        try {
            String pageId = create();
            String url = PAGES + "/" + pageId;
            data(send(put(url), saveBody(1, "감사에 표시하지 않을 합성 제목"), MemberRole.ADMIN), 200);
            error(send(put(url), saveBody(1, "오래된 초안"), MemberRole.ADMIN), 409, "PAGE_DOCUMENT_021");
            data(send(post(url + "/publication"), condition(2), MemberRole.ADMIN), 200);
            error(send(post(url + "/publication"), condition(1), MemberRole.OWNER), 409, "PAGE_DOCUMENT_021");
            error(send(post(url + "/publications/1/restoration"), condition(2), MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
            data(send(put(url), saveBody(2, "복원 전 초안"), MemberRole.ADMIN), 200);
            data(send(post(url + "/publications/2/restoration"), condition(3), MemberRole.OWNER), 200);
            data(send(get(url + "/publications"), null, MemberRole.ADMIN), 200);
            data(send(get(url + "/versions"), null, MemberRole.ADMIN), 200);
            data(send(get(url + "/versions/1"), null, MemberRole.OWNER), 200);
            error(send(get(url + "/versions/5"), null, MemberRole.ADMIN), 404, "PAGE_DOCUMENT_001");
            long deniedOperatorId = TestTokens.MEMBER_ID + 742L;
            String deniedToken = TestTokens.issuer(Instant.now()).issueAccessToken(deniedOperatorId, MemberRole.STAFF).tokenValue();
            error(send(get(url + "/versions/1").header(HttpHeaders.AUTHORIZATION, "Bearer " + deniedToken), null, null),
                403, "SECURITY_005");
            assertThat(versions.findVersion("sample", 5)).isEmpty();
            String target = " actorMemberId=" + TestTokens.MEMBER_ID + " target=page-document:" + pageId;
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=PAGE_DOCUMENT_CREATE" + target + " result=SUCCESS",
                "action=PAGE_DOCUMENT_SAVE" + target + " result=SUCCESS",
                "action=PAGE_DOCUMENT_SAVE" + target + " result=FAILURE",
                "action=PAGE_DOCUMENT_PUBLISH" + target + " result=SUCCESS",
                "action=PAGE_DOCUMENT_PUBLISH" + target + " result=FAILURE",
                "action=PAGE_DOCUMENT_RESTORE" + target + " result=FAILURE",
                "action=PAGE_DOCUMENT_SAVE" + target + " result=SUCCESS",
                "action=PAGE_DOCUMENT_RESTORE" + target + " result=SUCCESS",
                "action=ADMIN_ACCESS_DENIED actorMemberId=" + deniedOperatorId + " target=admin-api?method=GET&resource=pages result=FAILURE");
        } finally {
            logger.detachAppender(lines);
            lines.stop();
        }
    }

    private void assertPublicDocumentNotFound() throws Exception {
        var response = send(get(PUBLIC_PAGE), null, null);
        error(response, 404, "PAGE_DOCUMENT_001");
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }

    private void assertPublishedDocument(String expectedDocument) throws Exception {
        assertThat(data(send(get(PUBLIC_PAGE), null, null), 200))
            .isEqualTo(JSON.valueToTree(Map.of("documentJson", expectedDocument)));
    }

    private JsonNode historyPage(String url, int page, int size) throws Exception {
        return data(send(get(url).param("page", Integer.toString(page)).param("size", Integer.toString(size)), null, MemberRole.ADMIN), 200);
    }

    private MockHttpServletResponse competingSave(String url, String title, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        return send(put(url), saveBody(1, title), MemberRole.ADMIN);
    }

    private String create() throws Exception {
        return data(send(post(PAGES), createBody("sample", DOCUMENT), MemberRole.ADMIN), 201).get("pageId").stringValue();
    }

    private static String createBody(String slug, String documentJson) {
        return JSON.writeValueAsString(Map.of("slug", slug, "title", "합성 제목", "documentJson", documentJson));
    }

    private static String saveBody(int version, String title) {
        return JSON.writeValueAsString(Map.of("expectedVersion", version, "title", title, "documentJson", DOCUMENT));
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, String body, MemberRole role) throws Exception {
        if (role != null) {
            String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private static JsonNode data(MockHttpServletResponse response, int status) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        return JSON.readTree(response.getContentAsString()).get("dataBody");
    }

    private static void error(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        var envelope = JSON.readTree(response.getContentAsString());
        assertThat(envelope.at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
        assertThat(envelope.get("dataBody").isNull()).isTrue();
    }
}
