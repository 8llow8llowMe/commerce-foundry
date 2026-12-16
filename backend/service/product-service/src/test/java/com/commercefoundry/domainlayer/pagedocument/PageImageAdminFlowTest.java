package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageDocumentUseCase;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.storage.client.ObjectStorageClient;
import com.commercefoundry.storage.client.PresignedUpload;
import com.commercefoundry.storage.client.StoredObject;
import com.commercefoundry.support.EnabledWithDockerOrOnCi;
import com.commercefoundry.support.PageDocumentTestPostgres;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 페이지 이미지 업로드 발급 · 확정 · 관리자 미리보기 (#75). 실제 서명 JWT 와 PostgreSQL 원장 위에서 흐름을 돌리고 스토리지는 ObjectStorageClient 목으로 대체한다.
 * 같은 PostgreSQL 컨테이너와 정리 목록을 다른 페이지 문서 테스트와 공유한다.
 */
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@ActiveProfiles("test")
@AutoConfigureMockMvc
@EnabledWithDockerOrOnCi
@Execution(ExecutionMode.SAME_THREAD)
@ResourceLock(PageDocumentTestPostgres.RESOURCE_LOCK)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PageImageAdminFlowTest {
    private static final String PAGES = "/api/v1/admin/pages/";
    private static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final long AUTHOR = 21L;
    private static final long OPERATOR = TestTokens.MEMBER_ID;
    private static final String SOURCE_ETAG = "\"source-1\"";
    private static final String COPY_ETAG = "\"copy-1\"";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
    private static final String UPLOAD_BODY = "{\"contentType\":\"image/png\",\"contentLength\":12}";
    /** {@code PageImageProcessor.PREVIEW_CONCURRENCY} 와 같다. */
    private static final int PREVIEW_CONCURRENCY = 4;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PageDocumentTestPostgres.container();

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PageDocumentUseCase pages;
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

    @BeforeEach
    void storage() {
        when(storage.presignPut(anyString(), anyString(), anyLong())).thenReturn(new PresignedUpload(
            "https://storage.example.com/private?signature=secret", "PUT", Map.of("Content-Type", "image/png"), Instant.now().plusSeconds(300)));
        when(storage.readRange(anyString(), eq(12), eq(SOURCE_ETAG))).thenReturn(PNG);
    }

    @Test
    void issuesConfirmsAndReconfirmsAnUploadIntoTheLedgerAuditingOnlyThePage() throws Exception {
        long pageId = createPage("image-page");
        var logger = (Logger) LoggerFactory.getLogger(AdminAuditLog.LOGGER_NAME);
        var lines = new ListAppender<ILoggingEvent>();
        lines.start();
        logger.addAppender(lines);
        try {
            var issued = send(post(PAGES + pageId + "/image-uploads"), UPLOAD_BODY, MemberRole.ADMIN, OPERATOR);
            var ticket = data(issued, 201);
            assertThat(issued.getHeader(HttpHeaders.LOCATION)).isNull();
            String uploadKey = ticket.get("uploadKey").stringValue();
            assertThat(uploadKey).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.png");
            assertThat(ticket.get("method").stringValue()).isEqualTo("PUT");
            assertThat(ticket.at("/headers/Content-Type").stringValue()).isEqualTo("image/png");
            String source = sourceKey(pageId, OPERATOR, uploadKey);
            verify(storage).presignPut(source, "image/png", 12);
            uploaded(source);

            var confirmed = data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 200);
            String assetId = confirmed.get("assetId").stringValue();
            assertThat(assetId).matches("[0-9a-f-]{36}").isNotEqualTo(uploadKey.substring(0, 36));
            assertThat(confirmed.get("contentType").stringValue()).isEqualTo("image/png");
            assertThat(confirmed.get("contentLength").longValue()).isEqualTo(12);
            var row = jdbc.queryForMap("select * from product.page_document_asset");
            assertThat(row.get("asset_id")).hasToString(assetId);
            assertThat(row.get("upload_key")).hasToString(uploadKey.substring(0, 36));
            assertThat(row).containsEntry("page_id", pageId).containsEntry("uploaded_by", OPERATOR).containsEntry("media_type", "IMAGE")
                .containsEntry("content_type", "image/png").containsEntry("content_length", 12L);
            String objectKey = (String) row.get("object_key");
            assertThat(objectKey).matches("page-media/" + pageId + "/[0-9a-f]{64}\\.png").doesNotContain(assetId, uploadKey);
            verify(storage).copy(source, objectKey, "image/png", "private, no-store", SOURCE_ETAG);

            // 같은 키의 재확정은 원장 행을 그대로 돌려주고 스토리지를 다시 읽지 않는다
            assertThat(data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.OWNER, OPERATOR), 200)).isEqualTo(confirmed);
            verify(storage, times(1)).head(source);
            verify(storage, times(1)).copy(anyString(), anyString(), anyString(), anyString(), anyString());
            assertThat(jdbc.queryForObject("select count(*) from product.page_document_asset", Long.class)).isOne();

            String target = " actorMemberId=" + OPERATOR + " target=page-document:" + pageId;
            assertThat(lines.list).extracting(ILoggingEvent::getFormattedMessage).containsExactly(
                "action=PAGE_IMAGE_UPLOAD_ISSUE" + target + " result=SUCCESS",
                "action=PAGE_IMAGE_UPLOAD_CONFIRM" + target + " result=SUCCESS",
                "action=PAGE_IMAGE_UPLOAD_CONFIRM" + target + " result=SUCCESS");
        } finally {
            logger.detachAppender(lines);
            lines.stop();
        }
    }

    @Test
    void anotherPagesOrOperatorsKeyIsAMissingUploadAndInvalidInputIsRejected() throws Exception {
        long pageId = createPage("image-page");
        long otherPageId = createPage("other-page");
        String uploadKey = UUID.randomUUID() + ".png";
        uploaded(sourceKey(pageId, OPERATOR, uploadKey));
        data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 200);

        error(send(post(confirmPath(otherPageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_002");
        error(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR + 1), 404, "PAGE_DOCUMENT_002");
        error(send(post(confirmPath(pageId, uploadKey.replace(".png", ".webp"))), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_002");
        // 확정 전의 다른 페이지 키는 이 페이지 namespace 에 원본이 없어 같은 404 다
        error(send(post(confirmPath(pageId, UUID.randomUUID() + ".png")), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_002");
        error(send(post(confirmPath(otherPageId + 1000, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_001");
        error(send(post(PAGES + (otherPageId + 1000) + "/image-uploads"), UPLOAD_BODY, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_001");

        for (String malformed : List.of(uploadKey.toUpperCase().replace(".PNG", ".png"), uploadKey.replace(".png", ".gif"), "image.png")) {
            error(send(post(confirmPath(pageId, malformed)), null, MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_113");
        }
        String issue = PAGES + pageId + "/image-uploads";
        error(send(post(issue), "{\"contentType\":\"image/gif\",\"contentLength\":12}", MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_114");
        error(send(post(issue), "{\"contentLength\":12}", MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_114");
        error(send(post(issue), "{\"contentType\":\"image/png\",\"contentLength\":0}", MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_115");
        error(send(post(issue), "{\"contentType\":\"image/png\",\"contentLength\":10485761}", MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_115");
        error(send(post(issue), "{\"contentType\":\"image/png\"}", MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_115");
        error(send(post(PAGES + "0/image-uploads"), UPLOAD_BODY, MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_109");
        assertThat(data(send(post(issue), "{\"contentType\":\"image/png\",\"contentLength\":10485760}", MemberRole.ADMIN, OPERATOR), 201)
            .get("uploadKey").stringValue()).endsWith(".png");
        assertThat(jdbc.queryForObject("select count(*) from product.page_document_asset", Long.class)).isOne();
    }

    @Test
    void previewsOnlyThisPagesAssetAsPrivateSandboxedImageBytes() throws Exception {
        long pageId = createPage("image-page");
        long otherPageId = createPage("other-page");
        String uploadKey = UUID.randomUUID() + ".png";
        uploaded(sourceKey(pageId, OPERATOR, uploadKey));
        String assetId = data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 200).get("assetId").stringValue();
        String objectKey = jdbc.queryForObject("select object_key from product.page_document_asset", String.class);
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(12, "application/octet-stream", COPY_ETAG)));
        when(storage.read(objectKey, 12, COPY_ETAG)).thenReturn(PNG);

        for (MemberRole role : List.of(MemberRole.ADMIN, MemberRole.OWNER)) {
            var preview = send(get(previewPath(pageId, assetId)).accept(MediaType.parseMediaType("image/*")), null, role, OPERATOR + 7);
            assertThat(preview.getStatus()).isEqualTo(200);
            assertThat(preview.getContentType()).isEqualTo("image/png");
            assertThat(preview.getContentLength()).isEqualTo(PNG.length);
            assertThat(preview.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("private, no-store");
            assertThat(preview.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(preview.getHeader("Content-Security-Policy")).isEqualTo("sandbox");
            assertThat(preview.getContentAsByteArray()).isEqualTo(PNG);
        }

        // 이미지만 받겠다는 요청도 실패는 JSON 봉투다 — 도메인 오류 · 경로 변수 검증 · 형식 오류 모두
        for (MediaType accept : List.of(MediaType.IMAGE_PNG, MediaType.parseMediaType("image/*"))) {
            jsonError(send(get(previewPath(otherPageId, assetId)).accept(accept), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_003");
            jsonError(send(get(previewPath(0, assetId)).accept(accept), null, MemberRole.ADMIN, OPERATOR), 400, "PAGE_DOCUMENT_109");
            jsonError(send(get(PAGES + "abc/assets/" + assetId).accept(accept), null, MemberRole.ADMIN, OPERATOR), 400, "PRODUCT_198");
        }
        error(send(get(previewPath(pageId, assetId.toUpperCase())), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_003");
        error(send(get(previewPath(pageId, UUID.randomUUID().toString())), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_003");
        error(send(get(previewPath(pageId, "not-an-asset")), null, MemberRole.ADMIN, OPERATOR), 404, "PAGE_DOCUMENT_003");

        // 원장 행은 있는데 객체가 사라졌으면 503 이다. 포화가 아니므로 다시 시도 시점을 약속하지 않는다
        when(storage.head(objectKey)).thenReturn(Optional.empty());
        var missing = send(get(previewPath(pageId, assetId)).accept(MediaType.parseMediaType("image/*")), null, MemberRole.ADMIN, OPERATOR);
        jsonError(missing, 503, "PAGE_DOCUMENT_030");
        assertThat(missing.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
    }

    @Test
    void saturatedPreviewsAnswerRetryAfterWhileEveryPermitIsHeld() throws Exception {
        long pageId = createPage("image-page");
        String uploadKey = UUID.randomUUID() + ".png";
        uploaded(sourceKey(pageId, OPERATOR, uploadKey));
        String assetId = data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 200).get("assetId").stringValue();
        String objectKey = jdbc.queryForObject("select object_key from product.page_document_asset", String.class);
        when(storage.head(objectKey)).thenReturn(Optional.of(new StoredObject(12, "image/png", COPY_ETAG)));
        var reading = new CountDownLatch(PREVIEW_CONCURRENCY);
        var proceed = new CountDownLatch(1);
        when(storage.read(objectKey, 12, COPY_ETAG)).thenAnswer(invocation -> {
            reading.countDown();
            assertThat(proceed.await(10, TimeUnit.SECONDS)).isTrue();
            return PNG;
        });

        ExecutorService pool = Executors.newFixedThreadPool(PREVIEW_CONCURRENCY);
        try {
            List<Future<MockHttpServletResponse>> holders = new ArrayList<>();
            for (int i = 0; i < PREVIEW_CONCURRENCY; i++) {
                holders.add(pool.submit(() -> send(get(previewPath(pageId, assetId)), null, MemberRole.ADMIN, OPERATOR)));
            }
            assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();

            // 자리가 모두 잡혀 있으면 잠깐 기다린 뒤 Retry-After 를 붙인 503 JSON 봉투다
            var busy = send(get(previewPath(pageId, assetId)).accept(MediaType.parseMediaType("image/*")), null, MemberRole.ADMIN, OPERATOR);
            jsonError(busy, 503, "PAGE_DOCUMENT_030");
            assertThat(busy.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("1");

            proceed.countDown();
            for (var holder : holders) {
                var preview = holder.get(10, TimeUnit.SECONDS);
                assertThat(preview.getStatus()).isEqualTo(200);
                assertThat(preview.getContentAsByteArray()).isEqualTo(PNG);
            }
            // 응답을 다 쓴 미리보기가 자리를 돌려줘 다시 미리볼 수 있다
            assertThat(send(get(previewPath(pageId, assetId)), null, MemberRole.ADMIN, OPERATOR).getContentAsByteArray()).isEqualTo(PNG);
        } finally {
            proceed.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void limitsUploadAndPreviewToCatalogManagers() throws Exception {
        long pageId = createPage("image-page");
        String uploadKey = UUID.randomUUID() + ".png";
        String preview = previewPath(pageId, UUID.randomUUID().toString());
        error(send(post(PAGES + pageId + "/image-uploads"), UPLOAD_BODY, null, OPERATOR), 401, "SECURITY_001");
        error(send(post(confirmPath(pageId, uploadKey)), null, null, OPERATOR), 401, "SECURITY_001");
        error(send(get(preview), null, null, OPERATOR), 401, "SECURITY_001");
        jsonError(send(get(preview).accept(MediaType.parseMediaType("image/*")), null, null, OPERATOR), 401, "SECURITY_001");
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.MANAGER, MemberRole.STAFF)) {
            error(send(post(PAGES + pageId + "/image-uploads"), UPLOAD_BODY, role, OPERATOR), 403, "SECURITY_005");
            error(send(post(confirmPath(pageId, uploadKey)), null, role, OPERATOR), 403, "SECURITY_005");
            error(send(get(preview), null, role, OPERATOR), 403, "SECURITY_005");
        }
        verifyNoInteractions(storage);
    }

    @Test
    void aConcurrentConfirmThatCommitsFirstIsReturnedToTheLosingRequest() throws Exception {
        long pageId = createPage("image-page");
        String uploadKey = UUID.randomUUID() + ".png";
        String source = sourceKey(pageId, OPERATOR, uploadKey);
        uploaded(source);
        UUID winner = UUID.randomUUID();
        // 이 요청이 복사하는 동안 같은 키의 다른 확정이 원장 행을 커밋한다 — 이 요청의 INSERT 는 업로드 키 유일 제약에 진다
        doAnswer(invocation -> {
            jdbc.update("""
                insert into product.page_document_asset
                    (asset_id, upload_key, page_id, media_type, content_type, content_length, object_key, uploaded_by, created_at)
                values (?, ?, ?, 'IMAGE', 'image/png', 12, ?, ?, now())
                """, winner, UUID.fromString(uploadKey.substring(0, 36)), pageId, "page-media/" + pageId + "/" + "d".repeat(64) + ".png", OPERATOR);
            return null;
        }).when(storage).copy(eq(source), anyString(), anyString(), anyString(), anyString());

        var confirmed = data(send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR), 200);

        assertThat(confirmed.get("assetId").stringValue()).isEqualTo(winner.toString());
        assertThat(jdbc.queryForObject("select count(*) from product.page_document_asset", Long.class)).isOne();
        verify(storage, never()).delete(anyString());
    }

    /**
     * 같은 객체 키를 다른 업로드 키의 행이 먼저 커밋했으면 이 요청의 INSERT 는 객체 키 유일 제약({@code uk_page_document_asset_object_key})에 진다.
     * 다시 읽어도 이 업로드 키의 행은 없으니 재시도할 수 있는 503 이다. 실제 PostgreSQL 의 제약 이름 판정과, 제약 위반 로그에 키 값이 없는지도 본다.
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anObjectKeyTakenByAnotherUploadIsARetryableServiceFailure(CapturedOutput output) throws Exception {
        long pageId = createPage("image-page");
        String uploadKey = UUID.randomUUID() + ".png";
        String source = sourceKey(pageId, OPERATOR, uploadKey);
        uploaded(source);
        UUID otherUpload = UUID.randomUUID();
        var target = new AtomicReference<String>();
        doAnswer(invocation -> {
            target.set(invocation.getArgument(1));
            jdbc.update("""
                insert into product.page_document_asset
                    (asset_id, upload_key, page_id, media_type, content_type, content_length, object_key, uploaded_by, created_at)
                values (?, ?, ?, 'IMAGE', 'image/png', 12, ?, ?, now())
                """, UUID.randomUUID(), otherUpload, pageId, target.get(), OPERATOR);
            return null;
        }).when(storage).copy(eq(source), anyString(), anyString(), anyString(), anyString());

        var failed = send(post(confirmPath(pageId, uploadKey)), null, MemberRole.ADMIN, OPERATOR);

        error(failed, 503, "PAGE_DOCUMENT_030");
        assertThat(failed.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
        assertThat(jdbc.queryForObject("select upload_key from product.page_document_asset", UUID.class)).isEqualTo(otherUpload);
        assertThat(output.getAll()).contains("uk_page_document_asset_object_key")
            .doesNotContain(target.get()).doesNotContain(uploadKey.substring(0, 36)).doesNotContain(otherUpload.toString()).doesNotContain("Key (");
    }

    private long createPage(String slug) {
        return pages.create(slug, "원본", EMPTY, AUTHOR).pageId();
    }

    private void uploaded(String source) {
        when(storage.head(source)).thenReturn(Optional.of(new StoredObject(12, "image/png", SOURCE_ETAG)));
    }

    private static String sourceKey(long pageId, long actorId, String uploadKey) {
        return "uploads/page-media/" + pageId + "/" + actorId + "/" + uploadKey;
    }

    private static String confirmPath(long pageId, String uploadKey) {
        return PAGES + pageId + "/image-uploads/" + uploadKey + "/confirm";
    }

    private static String previewPath(long pageId, String assetId) {
        return PAGES + pageId + "/assets/" + assetId;
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, String body, MemberRole role, long memberId) throws Exception {
        if (role != null) {
            String token = TestTokens.issuer(Instant.now()).issueAccessToken(memberId, role).tokenValue();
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

    /** 미리보기의 실패는 요청의 Accept 와 무관하게 JSON 봉투다. */
    private static void jsonError(MockHttpServletResponse response, int status, String code) throws Exception {
        error(response, status, code);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
    }
}
