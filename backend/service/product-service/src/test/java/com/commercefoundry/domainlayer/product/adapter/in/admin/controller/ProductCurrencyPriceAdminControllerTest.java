package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductCurrencyPricesAdminResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.CurrencyChange;
import com.commercefoundry.domainlayer.product.application.command.ProductCurrencyPricesUpdateCommand.Pricing;
import com.commercefoundry.domainlayer.product.application.exception.ProductErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductException;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductPriceException;
import com.commercefoundry.domainlayer.product.application.port.in.ProductCurrencyPriceAdminUseCase;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** {@code GET · PATCH /api/v1/admin/products/{productId}/currency-prices} 진입 (#20 B2) — 권한 · 병합 본문 해석 · 필드 검증 · 오류 봉투 · 응답 모양. */
@WebMvcTest(ProductCurrencyPriceAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class ProductCurrencyPriceAdminControllerTest {

    static final String PATH = "/api/v1/admin/products/7/currency-prices";
    static final String VALID = "{\"version\":3,\"currencyPrices\":{\"USD\":{\"salePrice\":1237,\"skuAdditionalAmounts\":{\"11\":0}}}}";

    @Autowired MockMvcTester mvc;
    @MockitoBean ProductCurrencyPriceAdminUseCase currencyPrices;

    @Test
    @DisplayName("조회는 CATALOG_READ — 익명 401, CUSTOMER 403, STAFF · MANAGER · ADMIN · OWNER 200 이다")
    void getRequiresCatalogRead() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.get().uri(PATH).exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(get(MemberRole.CUSTOMER).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(currencyPrices);
        when(currencyPrices.getCurrencyPrices(7)).thenReturn(response());

        for (MemberRole role : List.of(MemberRole.STAFF, MemberRole.MANAGER, MemberRole.ADMIN, MemberRole.OWNER)) {
            assertThat(get(role)).as(role.name()).hasStatusOk();
        }
    }

    @Test
    @DisplayName("편집은 CATALOG_MANAGE — 익명 401, CUSTOMER · STAFF · MANAGER 403 이고 유스케이스에 닿지 않는다. ADMIN · OWNER 는 200 이다")
    void patchRequiresCatalogManage() {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.patch().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(VALID).exchange().getResponse(),
            SecurityErrorCode.UNAUTHORIZED);
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.STAFF, MemberRole.MANAGER)) {
            SecurityEnvelopeAssertions.assertEnvelope(patch(VALID, role).getResponse(), SecurityErrorCode.FORBIDDEN);
        }
        verifyNoInteractions(currencyPrices);
        when(currencyPrices.updateCurrencyPrices(any())).thenReturn(response());

        assertThat(patch(VALID, MemberRole.ADMIN)).hasStatusOk();
        assertThat(patch(VALID, MemberRole.OWNER)).hasStatusOk();
    }

    @Test
    @DisplayName("병합 본문 — 통화 null 은 통화 삭제, SKU null 은 SKU 삭제, 0 은 실제 0, 키 문자열 아이디를 받고, 정가 · SKU 맵 생략은 정가 없음 · SKU 보존이다")
    void bodyMapsToMergeCommand() {
        when(currencyPrices.updateCurrencyPrices(any())).thenReturn(response());
        String body = "{\"version\":\"3\",\"currencyPrices\":{\"USD\":{\"salePrice\":1237,\"listPrice\":1500,"
            + "\"skuAdditionalAmounts\":{\"4611686018427387905\":0,\"12\":350,\"13\":null}}}}";

        assertThat(patch(body, MemberRole.ADMIN)).hasStatusOk();

        var command = captured();
        assertThat(command.productId()).isEqualTo(7);
        assertThat(command.version()).isEqualTo(3);
        assertThat(command.actorMemberId()).isEqualTo(TestTokens.MEMBER_ID);
        assertThat(command.changes()).containsExactly(new CurrencyChange(USD,
            new Pricing(1237, 1500L, Map.of(4611686018427387905L, 0L, 12L, 350L), Set.of(13L))));

        clearInvocations(currencyPrices);
        assertThat(patch("{\"version\":3,\"currencyPrices\":{\"USD\":null}}", MemberRole.ADMIN)).hasStatusOk();
        assertThat(captured().changes()).containsExactly(new CurrencyChange(USD, null));

        clearInvocations(currencyPrices);
        assertThat(patch("{\"version\":3,\"currencyPrices\":{\"USD\":{\"salePrice\":0,\"listPrice\":null,\"skuAdditionalAmounts\":null}}}", MemberRole.ADMIN))
            .hasStatusOk();
        assertThat(captured().changes()).containsExactly(new CurrencyChange(USD, new Pricing(0, null, Map.of(), Set.of())));

        // 기준통화 키도 진입은 통과한다 — 상품 기준통화를 아는 서비스가 400 PRODUCT_PRICE_002 로 거절한다
        clearInvocations(currencyPrices);
        assertThat(patch("{\"version\":3,\"currencyPrices\":{\"USD\":null,\"KRW\":null}}", MemberRole.ADMIN)).hasStatusOk();
        assertThat(captured().changes()).extracting(CurrencyChange::currency).containsExactly(KRW, USD);
    }

    @Test
    @DisplayName("SKU 맵 100개는 통과한다")
    void acceptsHundredSkus() {
        when(currencyPrices.updateCurrencyPrices(any())).thenReturn(response());
        assertThat(patch(skuMapBody(100), MemberRole.ADMIN)).hasStatusOk();
        assertThat(captured().changes().getFirst().pricing().skuAmounts()).hasSize(100);
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    @DisplayName("필드 검증 · 역직렬화 오류는 서비스에 닿기 전에 400 과 정확한 코드다 — 소수 금액 · 모르는 통화 키는 PRODUCT_100 이다")
    void rejectsInvalidBodies(String body, String code) {
        assertThat(patch(body, MemberRole.ADMIN)).hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(currencyPrices);
    }

    static Stream<Arguments> invalidBodies() {
        return Stream.of(
            Arguments.of("{\"currencyPrices\":{\"USD\":null}}", "PRODUCT_EDIT_101"),
            Arguments.of("{\"version\":-1,\"currencyPrices\":{\"USD\":null}}", "PRODUCT_EDIT_101"),
            Arguments.of("{\"version\":1.5,\"currencyPrices\":{\"USD\":null}}", "PRODUCT_100"),
            Arguments.of("{\"version\":3}", "PRODUCT_PRICE_101"),
            Arguments.of("{\"version\":3,\"currencyPrices\":null}", "PRODUCT_PRICE_101"),
            Arguments.of("{\"version\":3,\"currencyPrices\":{}}", "PRODUCT_PRICE_101"),
            Arguments.of("{\"version\":3,\"currencyPrices\":{\"JPY\":null}}", "PRODUCT_100"),
            Arguments.of("{\"version\":3,\"currencyPrices\":{\"usd\":null}}", "PRODUCT_100"),
            Arguments.of(usd("\"skuAdditionalAmounts\":{\"11\":0}"), "PRODUCT_PRICE_102"),
            Arguments.of(usd("\"salePrice\":null"), "PRODUCT_PRICE_102"),
            Arguments.of(usd("\"salePrice\":-1"), "PRODUCT_PRICE_102"),
            Arguments.of(usd("\"salePrice\":100000001"), "PRODUCT_PRICE_102"),
            Arguments.of(usd("\"salePrice\":12.37"), "PRODUCT_100"),
            // 문자열로 감싼 소수도 절삭하지 않고 거절한다(문자열 정수 "350" 은 받는다)
            Arguments.of(usd("\"salePrice\":\"12.37\""), "PRODUCT_100"),
            Arguments.of(usd("\"salePrice\":1237,\"listPrice\":\"15.5\""), "PRODUCT_100"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"11\":\"3.5\"}"), "PRODUCT_100"),
            Arguments.of("{\"version\":\"1.5\",\"currencyPrices\":{\"USD\":null}}", "PRODUCT_100"),
            Arguments.of(usd("\"salePrice\":1237,\"listPrice\":-1"), "PRODUCT_PRICE_103"),
            Arguments.of(usd("\"salePrice\":1237,\"listPrice\":100000001"), "PRODUCT_PRICE_103"),
            Arguments.of(usd("\"salePrice\":1237,\"listPrice\":15.5"), "PRODUCT_100"),
            Arguments.of(skuMapBody(101), "PRODUCT_PRICE_104"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"0\":0}"), "PRODUCT_PRICE_104"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"-3\":0}"), "PRODUCT_PRICE_104"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"abc\":0}"), "PRODUCT_100"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"11\":-1}"), "PRODUCT_PRICE_105"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"11\":100000001}"), "PRODUCT_PRICE_105"),
            Arguments.of(usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{\"11\":3.5}"), "PRODUCT_100"),
            Arguments.of("{\"version\":3,\"currencyPrices\":", "PRODUCT_100"));
    }

    @Test
    @DisplayName("경로 상품 아이디가 양수가 아니면 조회 · 편집 모두 400 PRODUCT_105 다")
    void rejectsNonPositivePath() {
        assertThat(mvc.get().uri("/api/v1/admin/products/0/currency-prices").header(HttpHeaders.AUTHORIZATION, token(MemberRole.ADMIN)).exchange())
            .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_105");
        assertThat(mvc.patch().uri("/api/v1/admin/products/0/currency-prices").contentType(MediaType.APPLICATION_JSON).content(VALID)
            .header(HttpHeaders.AUTHORIZATION, token(MemberRole.ADMIN)).exchange())
            .hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_105");
        verifyNoInteractions(currencyPrices);
    }

    @ParameterizedTest
    @EnumSource(ProductPriceErrorCode.class)
    @DisplayName("서비스의 PRODUCT_PRICE_* 오류는 코드의 상태 · 문구로 봉투에 담긴다")
    void mapsDomainErrors(ProductPriceErrorCode code) {
        when(currencyPrices.updateCurrencyPrices(any())).thenThrow(new ProductPriceException(code));
        when(currencyPrices.getCurrencyPrices(anyLong())).thenThrow(new ProductPriceException(code));

        for (MvcTestResult result : List.of(patch(VALID, MemberRole.ADMIN), get(MemberRole.ADMIN))) {
            assertThat(result).hasStatus(code.getHttpStatus()).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code.getCode());
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage").isEqualTo(code.getMessage());
        }
    }

    @Test
    @DisplayName("재사용 코드 — 없는 상품 404 PRODUCT_001, 버전 충돌 409 PRODUCT_010")
    void mapsReusedProductErrors() {
        when(currencyPrices.getCurrencyPrices(anyLong())).thenThrow(new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
        when(currencyPrices.updateCurrencyPrices(any())).thenThrow(new ProductException(ProductErrorCode.PRODUCT_MODIFICATION_CONFLICT));

        assertThat(get(MemberRole.ADMIN)).hasStatus(HttpStatus.NOT_FOUND).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_001");
        assertThat(patch(VALID, MemberRole.ADMIN)).hasStatus(HttpStatus.CONFLICT).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PRODUCT_010");
    }

    @Test
    @DisplayName("응답 — 아이디는 문자열, 미등록 SKU 는 registered=false · additionalPrice=null, 정가 없음은 null 이다")
    void responseShape() {
        when(currencyPrices.getCurrencyPrices(7)).thenReturn(response());

        var result = get(MemberRole.ADMIN);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.productId").isEqualTo("7");
        assertThat(result).bodyJson().extractingPath("$.dataBody.version").isEqualTo(4);
        assertThat(result).bodyJson().extractingPath("$.dataBody.baseCurrency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.editableCurrencies").isEqualTo(List.of("USD"));
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].currency").isEqualTo("USD");
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].salePrice").isEqualTo(Map.of("amount", 1237, "currency", "USD"));
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].listPrice").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].skus[0].skuId").isEqualTo("11");
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].skus[0].registered").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].skus[0].additionalPrice.amount").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].skus[1].registered").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataBody.currencyPrices[0].skus[1].additionalPrice").isNull();
    }

    private ProductCurrencyPricesUpdateCommand captured() {
        var captor = ArgumentCaptor.forClass(ProductCurrencyPricesUpdateCommand.class);
        verify(currencyPrices).updateCurrencyPrices(captor.capture());
        return captor.getValue();
    }

    private static String usd(String fields) {
        return "{\"version\":3,\"currencyPrices\":{\"USD\":{" + fields + "}}}";
    }

    private static String skuMapBody(int size) {
        String entries = IntStream.rangeClosed(1, size).mapToObj(id -> "\"" + id + "\":0").collect(Collectors.joining(","));
        return usd("\"salePrice\":1237,\"skuAdditionalAmounts\":{" + entries + "}");
    }

    private static ProductCurrencyPricesAdminResponse response() {
        return ProductCurrencyPricesAdminResponse.builder().productId("7").version(4).baseCurrency("KRW").editableCurrencies(List.of("USD"))
            .currencyPrices(List.of(ProductCurrencyPricesAdminResponse.CurrencyPrice.builder().currency("USD").salePrice(MoneyItem.of(1237, "USD"))
                .skus(List.of(
                    ProductCurrencyPricesAdminResponse.SkuPrice.builder().skuId("11").registered(true).additionalPrice(MoneyItem.of(0, "USD")).build(),
                    ProductCurrencyPricesAdminResponse.SkuPrice.builder().skuId("12").registered(false).build()))
                .build()))
            .build();
    }

    private MvcTestResult get(MemberRole role) {
        return mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, token(role)).exchange();
    }

    private MvcTestResult patch(String body, MemberRole role) {
        return mvc.patch().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(body).header(HttpHeaders.AUTHORIZATION, token(role)).exchange();
    }

    private static String token(MemberRole role) {
        return "Bearer " + TestTokens.issuer(java.time.Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
