package com.commercefoundry.domainlayer.pagedocument.adapter.in.web.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import com.commercefoundry.domainlayer.pagedocument.adapter.in.web.dto.response.PageImageWebResponse;
import com.commercefoundry.domainlayer.pagedocument.application.exception.PageDocumentWebException;
import com.commercefoundry.domainlayer.pagedocument.application.port.in.PageImageWebUseCase;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.json.JsonMapper;

/**
 * 익명 게시 이미지 (#75). 로그인 없이 읽고, 성공은 원장 MIME · 길이 · 공개 5분 캐시 · nosniff · sandbox 로, 실패는 요청의 Accept 와 무관하게
 * {@code no-store} JSON 봉투로 답한다. 판정(현재 게시본 참조) · 동시 읽기 상한은 PageImageProcessorTest · PageDocumentPublishedQueryTest 가 본다.
 */
@WebMvcTest(PageImageWebController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class PageImageWebControllerTest {
    private static final String SLUG = "image-page";
    private static final String ASSET = "3c2b1a09-8f7e-4d6c-9b5a-0123456789ab";
    private static final String PATH = "/api/v1/pages/" + SLUG + "/assets/" + ASSET;
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<MediaType> ACCEPTS = List.of(MediaType.IMAGE_PNG, MediaType.parseMediaType("image/*"), MediaType.ALL);

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private PageImageWebUseCase images;

    @Test
    void anonymousReadServesTheLedgerMimeAsPubliclyCacheableSandboxedBytesAndReleasesTheLease() {
        var released = new AtomicInteger();
        given(images.getPublishedImage(SLUG, ASSET)).willReturn(new PageImageWebResponse("image/png", PNG, released::incrementAndGet));

        var response = get(PATH, MediaType.parseMediaType("image/*"));

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("image/png");
        assertThat(response.getContentLength()).isEqualTo(PNG.length);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("public, max-age=300");
        assertThat(response.getHeader(HttpHeaders.PRAGMA)).isNull();
        assertThat(response.getHeader(HttpHeaders.EXPIRES)).isNull();
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo("sandbox");
        assertThat(response.getContentAsByteArray()).isEqualTo(PNG);
        // 응답을 다 쓴 뒤 동시 읽기 자리를 한 번 돌려준다
        assertThat(released).hasValue(1);
    }

    @Test
    void failuresAreNoStoreJsonEnvelopesWhateverTheAccept() throws Exception {
        // 미게시 · 이전 게시본에만 있음 · 다른 페이지 · 없는 자산 · 형식 오류 아이디는 Facade 가 모두 같은 003 으로 낸다
        given(images.getPublishedImage(SLUG, ASSET)).willThrow(web(Reason.ASSET_NOT_FOUND));
        given(images.getPublishedImage("Bad-Slug", ASSET)).willThrow(web(Reason.SLUG));
        given(images.getPublishedImage("storage-down", ASSET)).willThrow(web(Reason.IMAGE_STORAGE));

        for (MediaType accept : ACCEPTS) {
            jsonError(get(PATH, accept), 404, "PAGE_DOCUMENT_003");
            jsonError(get("/api/v1/pages/Bad-Slug/assets/" + ASSET, accept), 400, "PAGE_DOCUMENT_101");
            var storage = get("/api/v1/pages/storage-down/assets/" + ASSET, accept);
            jsonError(storage, 503, "PAGE_DOCUMENT_030");
            // 스토리지 장애는 다시 시도 시점을 약속하지 않는다
            assertThat(storage.getHeader(HttpHeaders.RETRY_AFTER)).isNull();
        }
    }

    @Test
    void saturationAsksTheClientToRetryAfterASecond() throws Exception {
        given(images.getPublishedImage(SLUG, ASSET)).willThrow(web(Reason.PREVIEW_BUSY));

        var busy = get(PATH, MediaType.parseMediaType("image/*"));

        jsonError(busy, 503, "PAGE_DOCUMENT_030");
        assertThat(busy.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
    }

    @Test
    void onlyGetIsMappedAndOtherSubPathsAreNotThisEndpoint() {
        assertThat(mvc.post().uri(PATH).exchange().getResponse().getStatus()).isEqualTo(405);
        assertThat(mvc.get().uri(PATH + "/download").exchange().getResponse().getStatus()).isEqualTo(404);
    }

    private MockHttpServletResponse get(String path, MediaType accept) {
        return mvc.get().uri(path).accept(accept).exchange().getResponse();
    }

    private static PageDocumentWebException web(Reason reason) {
        return new PageDocumentWebException(new PageDocumentException(reason));
    }

    private static void jsonError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith(MediaType.APPLICATION_JSON_VALUE);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        var envelope = JSON.readTree(response.getContentAsString());
        assertThat(envelope.at("/dataHeader/resultCode").stringValue()).isEqualTo(code);
        assertThat(envelope.get("dataBody").isNull()).isTrue();
    }
}
