package com.commercefoundry.domainlayer.product.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.item.ProductCategoryInternalItem;
import com.commercefoundry.domainlayer.product.adapter.in.internal.dto.response.ProductCategoryInternalResponse;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCategoryInternalUseCase;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 리포트용 상품 대표 카테고리 벌크 조회의 HTTP 계약 — 허용 호출자(operations-service), {@code no-store}, 응답 모양(식별자 String), {@code ids} 검증 코드.
 *
 * <p>구성은 {@code SkuInternalControllerTest} 와 같다 — internal 체인 · 사용자 체인을 함께 올리고 인증 주체를 {@code @WithMockUser} 로 넣어
 * 핸들러의 허용 호출자({@code @PreAuthorize})를 본다. 서비스 토큰 서명 검증은 security-core 테스트와 서비스 인가 스모크가 본다.
 */
@WebMvcTest(ProductCategoryInternalController.class)
@Import({
    InternalResourceServerConfigurer.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class
})
class ProductCategoryInternalControllerTest {

    private static final String PATH = "/internal/v1/products/categories";
    private static final String OPERATIONS_SERVICE = "SERVICE_operations-service";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ProductCategoryInternalUseCase productCategoryInternalUseCase;

    @Nested
    @DisplayName("권한 · 응답")
    class Authorization {

        @Test
        @WithMockUser(authorities = OPERATIONS_SERVICE)
        @DisplayName("operations-service 권한이면 200 · no-store 이고 Response 봉투다 — 식별자는 String, 요청 순서 그대로 넘긴다")
        void operationsIsAllowed() {
            given(productCategoryInternalUseCase.getCategories(List.of(7302L, 7301L, 7302L))).willReturn(ProductCategoryInternalResponse.builder()
                .products(List.of(
                    item("7302", "1011", "저고리", "1001", "상의"),
                    item("7301", "1001", "상의", "1001", "상의")
                ))
                .build());

            MvcTestResult result = mvc.get().uri(PATH).param("ids", "7302,7301,7302").exchange();

            assertThat(result).hasStatusOk();
            assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
            assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].productId").isEqualTo("7302");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].categoryId").isEqualTo("1011");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].categoryName").isEqualTo("저고리");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].rootCategoryId").isEqualTo("1001");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].rootCategoryName").isEqualTo("상의");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[1].categoryId").isEqualTo("1001");
            assertThat(result).bodyJson().extractingPath("$.dataBody.products[1].rootCategoryId").isEqualTo("1001");
            verify(productCategoryInternalUseCase).getCategories(List.of(7302L, 7301L, 7302L));
        }

        @Test
        @WithMockUser(authorities = OPERATIONS_SERVICE)
        @DisplayName("ids 를 여러 번 나눠 보내도(ids=1&ids=2) 같은 목록이다 — 결과가 없으면 빈 배열이다")
        void repeatedParameter() {
            given(productCategoryInternalUseCase.getCategories(List.of(1L, 2L))).willReturn(ProductCategoryInternalResponse.builder().products(List.of()).build());

            MvcTestResult result = mvc.get().uri(PATH + "?ids=1&ids=2").exchange();

            assertThat(result).hasStatusOk();
            assertThat(result).bodyJson().extractingPath("$.dataBody.products").asArray().isEmpty();
        }

        @Test
        @WithMockUser(authorities = "SERVICE_order-service")
        @DisplayName("다른 서비스(order-service) 권한이면 403 · SECURITY_005 이고 유스케이스를 부르지 않는다")
        void otherServiceIsForbidden() {
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).param("ids", "1").exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
            verifyNoInteractions(productCategoryInternalUseCase);
        }

        @Test
        @WithMockUser(roles = "ADMIN")
        @DisplayName("회원 권한(ROLE_ADMIN)이어도 403 · SECURITY_005 다")
        void memberIsForbidden() {
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).param("ids", "1").exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
            verifyNoInteractions(productCategoryInternalUseCase);
        }

        @Test
        @DisplayName("서비스 토큰 없는 익명 요청은 internal 체인이 401 · SECURITY_007 로 막는다")
        void anonymousIsUnauthorized() {
            SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).param("ids", "1").exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
            verifyNoInteractions(productCategoryInternalUseCase);
        }

        @Test
        @WithMockUser(authorities = "SERVICE_order-service")
        @DisplayName("허용되지 않은 호출자도 형식이 틀리면 400 이다 — 메서드 검증이 @PreAuthorize 보다 먼저 돈다")
        void validationRunsBeforeAuthorization() {
            assertThat(mvc.get().uri(PATH).param("ids", "0")).hasStatus(HttpStatus.BAD_REQUEST);
            verifyNoInteractions(productCategoryInternalUseCase);
        }
    }

    @Nested
    @DisplayName("ids 검증")
    @WithMockUser(authorities = OPERATIONS_SERVICE)
    class IdsValidation {

        @Test
        @DisplayName("파라미터가 없으면 400 · PRODUCT_199")
        void missing() {
            assertBadRequest(mvc.get().uri(PATH).exchange(), "PRODUCT_199", "ids 파라미터는 필수입니다.");
        }

        @Test
        @DisplayName("ids= (빈 목록)이면 400 · PRODUCT_103")
        void empty() {
            assertBadRequest(mvc.get().uri(PATH).param("ids", "").exchange(), "PRODUCT_103", "ids 는 필수입니다.");
        }

        @Test
        @DisplayName("101개(중복 포함 원문 개수)면 400 · PRODUCT_104")
        void tooMany() {
            String ids = LongStream.rangeClosed(1, 100).mapToObj(String::valueOf).collect(Collectors.joining(",")) + ",1";

            assertBadRequest(mvc.get().uri(PATH).param("ids", ids).exchange(), "PRODUCT_104", "ids 는 최대 100개입니다.");
        }

        @Test
        @DisplayName("100개는 받는다")
        void hundredIsAllowed() {
            List<Long> ids = LongStream.rangeClosed(1, 100).boxed().toList();
            given(productCategoryInternalUseCase.getCategories(ids)).willReturn(ProductCategoryInternalResponse.builder().products(List.of()).build());

            assertThat(mvc.get().uri(PATH).param("ids", ids.stream().map(String::valueOf).collect(Collectors.joining(",")))).hasStatusOk();
        }

        @Test
        @DisplayName("음수가 섞이면 400 · PRODUCT_105")
        void negative() {
            assertBadRequest(mvc.get().uri(PATH).param("ids", "1,-3").exchange(), "PRODUCT_105", "id 는 양수여야 합니다.");
        }

        @Test
        @DisplayName("0 이면 400 · PRODUCT_105")
        void zero() {
            assertBadRequest(mvc.get().uri(PATH).param("ids", "0").exchange(), "PRODUCT_105", "id 는 양수여야 합니다.");
        }

        @Test
        @DisplayName("빈 원소(ids=1,,2)는 null 이 되어 400 · PRODUCT_105 다")
        void blankElement() {
            assertBadRequest(mvc.get().uri(PATH).param("ids", "1,,2").exchange(), "PRODUCT_105", "id 는 양수여야 합니다.");
        }

        @Test
        @DisplayName("숫자가 아니면 400 · PRODUCT_198")
        void notNumber() {
            assertBadRequest(mvc.get().uri(PATH).param("ids", "a").exchange(), "PRODUCT_198", "ids 파라미터 형식이 올바르지 않습니다.");
        }

        private void assertBadRequest(MvcTestResult result, String code, String message) {
            assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(false);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(message);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo(code);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("ids");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            verifyNoInteractions(productCategoryInternalUseCase);
        }
    }

    private static ProductCategoryInternalItem item(String productId, String categoryId, String categoryName, String rootCategoryId, String rootCategoryName) {
        return ProductCategoryInternalItem.builder()
            .productId(productId)
            .categoryId(categoryId)
            .categoryName(categoryName)
            .rootCategoryId(rootCategoryId)
            .rootCategoryName(rootCategoryName)
            .build();
    }
}
