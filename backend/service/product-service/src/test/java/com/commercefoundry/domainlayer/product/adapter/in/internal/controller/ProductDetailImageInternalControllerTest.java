package com.commercefoundry.domainlayer.product.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductDetailImageSourceInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.request.ProductDetailImageReplacementRequest;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageReplacementInternalResponse;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductDetailImageSourcesInternalResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductDetailImageReplacementCommand;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.port.in.ProductDetailImageInternalUseCase;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 두 internal API 의 HTTP 계약 (#678) — 허용 호출자, {@code no-store}, 응답 모양, 검증 · 업무 오류 코드. 구성은 {@code ProductCategoryInternalControllerTest} 와 같다. */
@WebMvcTest(ProductDetailImageInternalController.class)
@Import({
    InternalResourceServerConfigurer.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class
})
class ProductDetailImageInternalControllerTest {

    private static final String SOURCES = "/internal/v1/products/7301/detail-image-sources";
    private static final String REPLACEMENT = "/internal/v1/products/7301/detail-image-replacement";
    private static final String OPERATIONS_SERVICE = "SERVICE_operations-service";
    private static final String HASH = "a".repeat(64);
    private static final String KEY = "products/migrated/" + "b".repeat(64) + ".png";
    private static final String BODY = body("3", approval(HASH, KEY));

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductDetailImageInternalUseCase useCase;

    @Test
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    @DisplayName("출처 조회는 200 · no-store 이고 식별자는 String 이다")
    void sources() {
        given(useCase.getSources(7301L)).willReturn(ProductDetailImageSourcesInternalResponse.builder().productId("7301").version(3)
            .sources(List.of(ProductDetailImageSourceInternalItem.builder().sourceSha256(HASH).source("https://images.example.com/1.jpg").build()))
            .unresolvedReferences(4).truncated(true).build());

        MvcTestResult result = mvc.get().uri(SOURCES).exchange();

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("productId", "7301", "version", 3,
            "sources", List.of(Map.of("sourceSha256", HASH, "source", "https://images.example.com/1.jpg")), "unresolvedReferences", 4, "truncated", true));
    }

    @Test
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    @DisplayName("교체는 200 · no-store 이고 승인을 해시 → 키로 넘긴다")
    void replacement() {
        given(useCase.replace(any())).willReturn(ProductDetailImageReplacementInternalResponse.builder().productId("7301").version(4)
            .replacedReferences(3).replacedImages(2).unresolvedReferences(2).unconfirmedReferences(1).sanitized(true).build());

        MvcTestResult result = post(BODY);

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("productId", "7301", "version", 4, "replacedReferences", 3,
            "replacedImages", 2, "unresolvedReferences", 2, "unconfirmedReferences", 1, "sanitized", true));
        verify(useCase).replace(new ProductDetailImageReplacementCommand(7301L, 3L, Map.of(HASH, KEY)));
    }

    @Test
    @DisplayName("서비스 토큰이 없으면 401 · SECURITY_007 이다")
    void anonymousIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(SOURCES).exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(post(BODY).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @Test
    @WithMockUser(authorities = {"SERVICE_order-service", "ROLE_ADMIN"})
    @DisplayName("operations-service 가 아닌 서비스 · 회원 권한이면 403 · SECURITY_005 다")
    void otherCallerIsForbidden() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(SOURCES).exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
        SecurityEnvelopeAssertions.assertEnvelope(post(BODY).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @EnumSource(ProductDetailImageErrorCode.class)
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    @DisplayName("업무 오류는 코드의 HTTP 상태와 봉투로 나간다 — 상품 없음 · 버전 충돌은 기존 코드를 쓴다")
    void domainErrors(ProductDetailImageErrorCode code) {
        given(useCase.getSources(7301L)).willThrow(new ProductDetailImageException(code));
        assertError(mvc.get().uri(SOURCES).exchange(), code.getHttpStatus(), code.getCode());

        given(useCase.replace(any())).willThrow(new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));
        assertError(post(BODY), HttpStatus.CONFLICT, "PRODUCT_010");
    }

    @Test
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    @DisplayName("승인 0건 · 빈 원소 · 101건 · 겹친 해시 · 잘못된 버전 · 상품 아이디는 400 이다")
    void rejectsInvalidRequest() {
        assertError(post(body("3", "")), HttpStatus.BAD_REQUEST, "PRODUCT_DETAIL_IMAGE_101");
        assertError(post("{\"version\":3}"), HttpStatus.BAD_REQUEST, "PRODUCT_DETAIL_IMAGE_101");
        assertError(post(body("3", "null")), HttpStatus.BAD_REQUEST, "PRODUCT_DETAIL_IMAGE_101");
        assertError(post(body("3", approvals(101))), HttpStatus.BAD_REQUEST, "PRODUCT_DETAIL_IMAGE_102");
        assertError(post(body("3", approval(HASH, KEY) + "," + approval(HASH, KEY))), HttpStatus.BAD_REQUEST, "PRODUCT_DETAIL_IMAGE_105");
        assertError(post(body("null", approval(HASH, KEY))), HttpStatus.BAD_REQUEST, "PRODUCT_EDIT_101");
        assertError(post(body("-1", approval(HASH, KEY))), HttpStatus.BAD_REQUEST, "PRODUCT_EDIT_101");
        assertError(post("{"), HttpStatus.BAD_REQUEST, "PRODUCT_100");
        assertError(mvc.get().uri("/internal/v1/products/0/detail-image-sources").exchange(), HttpStatus.BAD_REQUEST, "PRODUCT_105");
        verifyNoInteractions(useCase);

        assertThat(post(body("0", approvals(100)))).hasStatusOk();
    }

    @ParameterizedTest
    @CsvSource({
        "PRODUCT_DETAIL_IMAGE_103, AAAA, products/migrated/{b}.png",
        "PRODUCT_DETAIL_IMAGE_103, https://images.example.com/1.jpg, products/migrated/{b}.png",
        "PRODUCT_DETAIL_IMAGE_104, {a}, products/migrated/{b}.gif",
        "PRODUCT_DETAIL_IMAGE_104, {a}, products/media/{b}.png",
        "PRODUCT_DETAIL_IMAGE_104, {a}, https://media.example.test/products/migrated/{b}.png"
    })
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    @DisplayName("해시 · 관리 키 형식이 틀리면 400 이고 응답에 보낸 값을 되돌리지 않는다")
    void rejectsMalformedApproval(String code, String hash, String key) {
        String sentKey = key.replace("{b}", "b".repeat(64));

        MvcTestResult result = post(body("3", approval(hash.replace("{a}", HASH), sentKey)));

        assertError(result, HttpStatus.BAD_REQUEST, code);
        assertThat(result).bodyText().doesNotContain("example", "b".repeat(64));
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("요청 · 명령 · 출처의 문자열 표현에 키 · 주소가 없다")
    void redactsToString() {
        var request = new ProductDetailImageReplacementRequest(3L, List.of(new ProductDetailImageReplacementRequest.Approval(HASH, KEY)));
        var item = new ProductDetailImageSourceInternalItem(HASH, "https://images.example.com/1.jpg");

        assertThat(request + " " + request.approvals() + " " + request.toCommand(7301L) + " " + item).doesNotContain("migrated", "example", HASH);
    }

    private MvcTestResult post(String body) {
        return mvc.post().uri(REPLACEMENT).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static void assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private static String approvals(int count) {
        return IntStream.range(0, count).mapToObj(index -> approval("%064x".formatted(index), KEY)).collect(Collectors.joining(","));
    }

    private static String approval(String hash, String key) {
        return "{\"sourceSha256\":\"" + hash + "\",\"storageKey\":\"" + key + "\"}";
    }

    private static String body(String version, String approvals) {
        return "{\"version\":" + version + ",\"approvals\":[" + approvals + "]}";
    }
}
