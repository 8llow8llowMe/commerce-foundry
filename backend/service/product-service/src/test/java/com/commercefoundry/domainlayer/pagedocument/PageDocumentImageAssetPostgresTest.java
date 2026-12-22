package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.StoredObject;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.PageDocumentTestPostgres;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스키마 2 쓰기를 연 상태의 페이지 이미지 참조 (#75). 설정이 공유 컨텍스트와 달라 별도 클래스로 둔다 — 같은 PostgreSQL 컨테이너와 정리 목록을 쓴다.
 * 자산 행은 확정 흐름이 만드는 모양대로 넣는다 — 자산 아이디 · 업로드 키 · 객체 키가 서로 다르다. 스토리지는 ObjectStorageClient 목이다.
 */
@SpringBootTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "page-document.schema-v2-write-enabled=true"})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(PageDocumentTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PageDocumentImageAssetPostgresTest {
    private static final String SLUG = "image-page";
    private static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final long AUTHOR = 21L;
    private static final UUID ASSET = UUID.fromString("0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64");
    private static final UUID SECOND_ASSET = UUID.fromString("3c2b1a09-8f7e-4d6c-9b5a-0123456789ab");
    private static final UUID FOREIGN_ASSET = UUID.fromString("9a1f2e3d-4c5b-4a69-8877-665544332211");
    private static final UUID MISSING_ASSET = UUID.fromString("5f0c6b1e-2a3d-4e8f-9a7b-112233445566");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PageDocumentTestPostgres.container();

    @Autowired PageDocumentUseCase pages;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @MockitoBean ObjectStorageClient storage;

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
    void savesPublishesAndRestoresAnImageDocumentOwnedByThePage() {
        long pageId = pages.create(SLUG, "원본", EMPTY, AUTHOR).pageId();
        insertAsset(ASSET, pageId);
        insertAsset(SECOND_ASSET, pageId);
        String imageDocument = imageDocument(ASSET, SECOND_ASSET, ASSET);

        var saved = pages.append(pageId, 1, "이미지 초안", imageDocument, AUTHOR).version();
        assertThat(saved.version()).isEqualTo(2);
        assertThat(saved.schemaVersion()).isEqualTo(2);
        assertThat(saved.documentJson()).isEqualTo(imageDocument);
        var publication = pages.publish(pageId, 2, AUTHOR);
        assertThat(publication.version()).isEqualTo(2);

        pages.append(pageId, 2, "텍스트 초안", EMPTY, AUTHOR);
        var restored = pages.restorePublication(pageId, 2, 3, AUTHOR).version();
        assertThat(restored.version()).isEqualTo(4);
        assertThat(restored.schemaVersion()).isEqualTo(2);
        assertThat(restored.documentJson()).isEqualTo(imageDocument);
        assertThat(restored.authoredBy()).isEqualTo(AUTHOR);
        assertThat(pages.publicationHistory(pageId, 0, 20).getContent()).containsExactly(publication);
        assertThat(pages.append(SLUG, 4, "slug 저장", imageDocument, AUTHOR).version()).isEqualTo(5);

        // 버전마다 그 버전이 참조한 자산을 중복 없이 기록한다 — 생성(1)·텍스트 초안(3)은 0건, 저장(2)·복원(4)·slug 저장(5)은 2건. 게시는 쓰지 않는다
        assertThat(referencesByVersion(pageId)).containsExactly(
            Map.entry(2, Set.of(ASSET, SECOND_ASSET)), Map.entry(4, Set.of(ASSET, SECOND_ASSET)), Map.entry(5, Set.of(ASSET, SECOND_ASSET)));
    }

    /**
     * 익명 게시 이미지 (#75). 현재 게시본이 참조하는 자산만 바이트로 내주고, 미게시 · 최신 초안에만 있음 · 이전 게시본에만 있음 · 다른 페이지는 같은 404 다.
     * 재게시로 이미지를 빼면 원본 서버는 바로 404 다(공유 캐시는 최대 5분).
     */
    @Test
    void anonymousReadsServeOnlyImagesReferencedByTheCurrentPublication() throws Exception {
        long pageId = pages.create(SLUG, "원본", EMPTY, AUTHOR).pageId();
        long otherPageId = pages.create("other-page", "다른 페이지", EMPTY, AUTHOR).pageId();
        String objectKey = insertAsset(ASSET, pageId);
        insertAsset(SECOND_ASSET, pageId);
        insertAsset(FOREIGN_ASSET, otherPageId);
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(WEBP.length, "image/webp", "\"copy-1\"")));
        when(storage.read(objectKey, WEBP.length, "\"copy-1\"")).thenReturn(WEBP);

        pages.append(pageId, 1, "이미지 초안", imageDocument(ASSET), AUTHOR);
        // 게시 전에는 초안이 참조해도 읽을 수 없다
        publicError(anonymous(SLUG, ASSET), 404, "PAGE_DOCUMENT_003");
        pages.publish(pageId, 2, AUTHOR);

        var image = anonymous(SLUG, ASSET);
        assertThat(image.getStatus()).isEqualTo(200);
        assertThat(image.getContentType()).isEqualTo("image/webp");
        assertThat(image.getContentLength()).isEqualTo(WEBP.length);
        assertThat(image.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("public, max-age=300");
        assertThat(image.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(image.getHeader("Content-Security-Policy")).isEqualTo("sandbox");
        assertThat(image.getContentAsByteArray()).isEqualTo(WEBP);

        // 같은 페이지 자산이라도 현재 게시본이 참조하지 않으면, 다른 페이지 자산이나 다른 slug 로는 같은 404 다
        publicError(anonymous(SLUG, SECOND_ASSET), 404, "PAGE_DOCUMENT_003");
        publicError(anonymous(SLUG, FOREIGN_ASSET), 404, "PAGE_DOCUMENT_003");
        publicError(anonymous("other-page", ASSET), 404, "PAGE_DOCUMENT_003");
        publicError(anonymous("missing-page", ASSET), 404, "PAGE_DOCUMENT_003");
        publicError(anonymous(SLUG, ASSET.toString().toUpperCase()), 404, "PAGE_DOCUMENT_003");
        publicError(anonymous("Bad_Slug", ASSET), 400, "PAGE_DOCUMENT_101");

        // 최신 초안에서 바꿔도 재게시 전에는 공개본이 그대로다. 재게시하면 이전 게시본에만 있는 이미지는 바로 404 다
        pages.append(pageId, 2, "교체 초안", imageDocument(SECOND_ASSET), AUTHOR);
        assertThat(anonymous(SLUG, ASSET).getStatus()).isEqualTo(200);
        publicError(anonymous(SLUG, SECOND_ASSET), 404, "PAGE_DOCUMENT_003");
        pages.publish(pageId, 3, AUTHOR);
        publicError(anonymous(SLUG, ASSET), 404, "PAGE_DOCUMENT_003");
    }

    @Test
    void rejectsImagesMissingFromTheLedgerOrOwnedByAnotherPageBeforeAnyWrite() throws Exception {
        long pageId = pages.create(SLUG, "원본", EMPTY, AUTHOR).pageId();
        long otherPageId = pages.create("other-page", "다른 페이지", EMPTY, AUTHOR).pageId();
        insertAsset(ASSET, pageId);
        insertAsset(FOREIGN_ASSET, otherPageId);

        failsWith(() -> pages.append(pageId, 1, "다른 페이지 이미지", imageDocument(FOREIGN_ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        failsWith(() -> pages.append(pageId, 1, "없는 이미지", imageDocument(MISSING_ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        // 한 번의 조회에 내 이미지와 다른 페이지 이미지가 함께 들어가도 하나라도 남의 것이면 거절한다
        failsWith(() -> pages.append(pageId, 1, "섞인 이미지", imageDocument(ASSET, FOREIGN_ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        failsWith(() -> pages.append(SLUG, 1, "다른 페이지 이미지", imageDocument(FOREIGN_ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        failsWith(() -> pages.create("new-page", "새 페이지", imageDocument(ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        failsWith(() -> pages.append(otherPageId + 1, 1, "없는 페이지", imageDocument(ASSET), AUTHOR), Reason.NOT_FOUND);

        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        String body = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "섞인 이미지", "documentJson", imageDocument(ASSET, FOREIGN_ASSET)));
        var response = mvc.perform(put("/api/v1/admin/pages/" + pageId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(400);
        assertThat(JSON.readTree(response.getContentAsString()).at("/dataHeader/resultCode").stringValue()).isEqualTo("PAGE_DOCUMENT_112");

        assertThat(pages.latest(pageId).version().version()).isOne();
        assertThat(pages.findVersion("new-page", 1)).isEmpty();
        assertThat(pages.append(pageId, 1, "내 이미지", imageDocument(ASSET), AUTHOR).version().version()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"hero", "story", "detail"})
    void nestedImageRequiresPageOwnershipAndFollowsPublication(String type) throws Exception {
        long pageId = pages.create(SLUG, "원본", EMPTY, AUTHOR).pageId();
        long otherPageId = pages.create("other-page", "다른 페이지", EMPTY, AUTHOR).pageId();
        String objectKey = insertAsset(ASSET, pageId);
        insertAsset(FOREIGN_ASSET, otherPageId);
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(WEBP.length, "image/webp", "\"page-copy\"")));
        when(storage.read(objectKey, WEBP.length, "\"page-copy\"")).thenReturn(WEBP);

        String document = nestedImageDocument(type, ASSET);
        failsWith(() -> pages.create("new-page", "새 페이지", document, AUTHOR), Reason.ASSET_REFERENCE);
        failsWith(() -> pages.append(pageId, 1, "이미지 초안", nestedImageDocument(type, MISSING_ASSET), AUTHOR), Reason.ASSET_REFERENCE);
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        String foreign = JSON.writeValueAsString(Map.of("expectedVersion", 1, "title", "이미지 초안", "documentJson", nestedImageDocument(type, FOREIGN_ASSET)));
        var rejected = mvc.perform(put("/api/v1/admin/pages/" + pageId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(foreign))
            .andReturn().getResponse();
        assertThat(rejected.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(rejected.getContentAsString()).at("/dataHeader/resultCode").stringValue()).isEqualTo("PAGE_DOCUMENT_112");
        assertThat(referencesByVersion(pageId)).isEmpty();

        var saved = pages.append(pageId, 1, "이미지 초안", document, AUTHOR).version();
        assertThat(saved.version()).isEqualTo(2);
        assertThat(saved.documentJson()).isEqualTo(document);
        publicError(anonymous(SLUG, ASSET), 404, "PAGE_DOCUMENT_003");
        pages.publish(pageId, 2, AUTHOR);
        var publishedPage = mvc.perform(get("/api/v1/pages/" + SLUG)).andReturn().getResponse();
        assertThat(publishedPage.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(publishedPage.getContentAsString()).at("/dataBody/documentJson").stringValue()).isEqualTo(document);
        var publishedImage = anonymous(SLUG, ASSET);
        assertThat(publishedImage.getStatus()).isEqualTo(200);
        assertThat(publishedImage.getContentAsByteArray()).isEqualTo(WEBP);
        publicError(anonymous("other-page", ASSET), 404, "PAGE_DOCUMENT_003");

        pages.append(pageId, 2, "이미지 없는 초안", EMPTY, AUTHOR);
        pages.publish(pageId, 3, AUTHOR);
        publicError(anonymous(SLUG, ASSET), 404, "PAGE_DOCUMENT_003");
        var restored = pages.restorePublication(pageId, 2, 3, AUTHOR).version();
        assertThat(restored.version()).isEqualTo(4);
        assertThat(restored.documentJson()).isEqualTo(document);
        assertThat(referencesByVersion(pageId)).containsExactly(Map.entry(2, Set.of(ASSET)), Map.entry(4, Set.of(ASSET)));
        publicError(anonymous(SLUG, ASSET), 404, "PAGE_DOCUMENT_003");
        pages.publish(pageId, 4, AUTHOR);
        assertThat(anonymous(SLUG, ASSET).getStatus()).isEqualTo(200);
    }

    private String insertAsset(UUID assetId, long pageId) {
        // 객체 키와 업로드 키는 자산 아이디와 무관한 값이다
        String objectKey = "page-media/" + pageId + "/" + UUID.randomUUID() + ".webp";
        jdbc.update("""
            insert into product.page_document_asset
                (asset_id, upload_key, page_id, media_type, content_type, content_length, object_key, uploaded_by, created_at)
            values (?, ?, ?, 'IMAGE', 'image/webp', ?, ?, ?, now())
            """, assetId, UUID.randomUUID(), pageId, WEBP.length, objectKey, AUTHOR);
        return objectKey;
    }

    private Map<Integer, Set<UUID>> referencesByVersion(long pageId) {
        Map<Integer, Set<UUID>> references = new LinkedHashMap<>();
        jdbc.query("select version_number, asset_id from product.page_document_version_asset where page_id = ? order by version_number",
            row -> {
                references.computeIfAbsent(row.getInt("version_number"), version -> new HashSet<>()).add(row.getObject("asset_id", UUID.class));
            }, pageId);
        return references;
    }

    private MockHttpServletResponse anonymous(String slug, Object assetId) throws Exception {
        return mvc.perform(get("/api/v1/pages/" + slug + "/assets/" + assetId).accept(MediaType.parseMediaType("image/*"))).andReturn().getResponse();
    }

    private static void publicError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(JSON.readTree(response.getContentAsString()).at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
    }

    private static String imageDocument(UUID... assetIds) {
        String blocks = Stream.of(assetIds)
            .map(assetId -> "{\"type\":\"image\",\"desktopSpan\":6,\"mobileSpan\":12,\"assetId\":\"%s\",\"decorative\":true}".formatted(assetId))
            .collect(Collectors.joining(","));
        return "{\"schemaVersion\":2,\"blocks\":[" + blocks + "]}\n";
    }

    private static String nestedImageDocument(String type, UUID assetId) {
        String body = "hero".equals(type) ? "" : ",\"body\":{\"ko\":\"첫 문단\\n두 번째 문단\"}";
        return """
            {"schemaVersion":2,"blocks":[{"type":"%s","desktopSpan":12,"mobileSpan":12,"title":{"ko":"겨울 이야기"}%s,
              "image":{"assetId":"%s","decorative":false,"alt":{"ko":"겨울 한복","en":"Winter hanbok"}}}]}
            """.formatted(type, body, assetId);
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
