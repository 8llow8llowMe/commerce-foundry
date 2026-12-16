package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.PageDocumentTestPostgres;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스키마 2 쓰기를 연 상태의 페이지 이미지 참조 (#75). 설정이 공유 컨텍스트와 달라 별도 클래스로 둔다 — 같은 PostgreSQL 컨테이너와 정리 목록을 쓴다.
 * 자산 행은 확정 흐름(후속 PR)이 만드는 모양대로 넣는다 — 자산 아이디 · 업로드 키 · 객체 키가 서로 다르다.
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

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PageDocumentTestPostgres.container();

    @Autowired PageDocumentUseCase pages;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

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

    private void insertAsset(UUID assetId, long pageId) {
        // 객체 키와 업로드 키는 자산 아이디와 무관한 값이다
        jdbc.update("""
            insert into product.page_document_asset
                (asset_id, upload_key, page_id, media_type, content_type, content_length, object_key, uploaded_by, created_at)
            values (?, ?, ?, 'IMAGE', 'image/webp', 1024, ?, ?, now())
            """, assetId, UUID.randomUUID(), pageId, "page-media/" + pageId + "/" + UUID.randomUUID() + ".webp", AUTHOR);
    }

    private static String imageDocument(UUID... assetIds) {
        String blocks = Stream.of(assetIds)
            .map(assetId -> "{\"type\":\"image\",\"desktopSpan\":6,\"mobileSpan\":12,\"assetId\":\"%s\",\"decorative\":true}".formatted(assetId))
            .collect(Collectors.joining(","));
        return "{\"schemaVersion\":2,\"blocks\":[" + blocks + "]}\n";
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
