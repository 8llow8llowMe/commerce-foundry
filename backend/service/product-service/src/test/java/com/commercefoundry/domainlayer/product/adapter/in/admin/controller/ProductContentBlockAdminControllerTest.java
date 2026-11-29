package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.ProductContentBlocksAdminResponse;
import com.commercefoundry.domainlayer.product.application.command.ProductContentBlocksUpdateCommand;
import com.commercefoundry.domainlayer.product.application.port.in.ProductContentBlockAdminUseCase;
import com.commercefoundry.domainlayer.product.domain.model.ProductContentBlockType;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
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

/** {@code PUT /api/v1/admin/products/{productId}/content-blocks} 진입 검증 (#810) — 권한 · 필드 검증 · 정규화 · 응답 모양. */
@WebMvcTest(ProductContentBlockAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class ProductContentBlockAdminControllerTest {

    static final String PATH = "/api/v1/admin/products/7/content-blocks";
    static final String CRAFT = "{\"type\":\"CRAFT\",\"title\":\"손바느질로 마감한 깃\"}";
    static final String FIT = "{\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\"M\"}}";

    @Autowired MockMvcTester mvc;
    @MockitoBean ProductContentBlockAdminUseCase contentBlocks;

    @Test
    @DisplayName("ADMIN 만 쓰고, 행위자는 토큰에서 오며, 문자열은 앞뒤 공백을 빼고 빈 값은 null 이고 imageIds 는 문자열 아이디를 받는다")
    void requiresAdminAndNormalizes() {
        String body = "{\"version\":3,\"blocks\":["
            + "{\"type\":\"CRAFT\",\"title\":\"  손바느질로 마감한 깃  \",\"titleEn\":\" \",\"bodyHtml\":\"<p>깃</p>\",\"bodyHtmlEn\":\"  \","
            + "\"imageIds\":[\"4611686018427387905\",\"12\"]},"
            + "{\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\" M \",\"note\":\"  어깨가 넓어요 \",\"noteEn\":\"\"}}]}";
        SecurityEnvelopeAssertions.assertEnvelope(mvc.put().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
            .exchange().getResponse(), SecurityErrorCode.UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(mvc.put().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
            .header(HttpHeaders.AUTHORIZATION, token(MemberRole.CUSTOMER)).exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(contentBlocks);
        when(contentBlocks.replaceContentBlocks(any())).thenReturn(response());

        var result = put(body, MemberRole.ADMIN);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.productId").isEqualTo("7");
        var captured = ArgumentCaptor.forClass(ProductContentBlocksUpdateCommand.class);
        verify(contentBlocks).replaceContentBlocks(captured.capture());
        var command = captured.getValue();
        assertThat(command.productId()).isEqualTo(7);
        assertThat(command.version()).isEqualTo(3);
        assertThat(command.actorMemberId()).isEqualTo(TestTokens.MEMBER_ID);
        assertThat(command.blocks()).hasSize(2);
        var craft = command.blocks().getFirst();
        assertThat(craft.type()).isEqualTo(ProductContentBlockType.CRAFT);
        assertThat(craft.title()).isEqualTo("손바느질로 마감한 깃");
        assertThat(craft.titleEn()).isNull();
        assertThat(craft.bodyHtml()).isEqualTo("<p>깃</p>");
        assertThat(craft.bodyHtmlEn()).isNull();
        assertThat(craft.imageIds()).containsExactly(4611686018427387905L, 12L);
        assertThat(craft.fit()).isNull();
        var fit = command.blocks().get(1);
        assertThat(fit.type()).isEqualTo(ProductContentBlockType.FIT);
        assertThat(fit.imageIds()).isEmpty();
        assertThat(fit.fit()).isEqualTo(new ProductContentBlocksUpdateCommand.Fit(165, "M", "어깨가 넓어요", null));
    }

    @Test
    @DisplayName("응답은 productId 문자열 · 오른 version · sanitized 를 낸다")
    void responseShape() {
        when(contentBlocks.replaceContentBlocks(any())).thenReturn(response());

        var result = put("{\"version\":3,\"blocks\":[]}", MemberRole.ADMIN);

        assertThat(result).hasStatusOk().bodyJson().extractingPath("$.dataBody.version").isEqualTo(4);
        assertThat(result).bodyJson().extractingPath("$.dataBody.sanitized").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.contentBlocks").isEqualTo(List.of());
    }

    @Test
    @DisplayName("빈 배열과 10개 블록은 진입을 통과하고, 유형과 fit 의 관계는 진입이 아니라 서비스가 판정한다")
    void passesBoundaryAndLeavesCompositionToTheService() {
        when(contentBlocks.replaceContentBlocks(any())).thenReturn(response());

        assertThat(put("{\"version\":0,\"blocks\":[]}", MemberRole.ADMIN)).hasStatusOk();
        assertThat(put("{\"version\":0,\"blocks\":[" + String.join(",", Collections.nCopies(10, CRAFT)) + "]}", MemberRole.ADMIN)).hasStatusOk();
        // FIT 에 fit 이 없는 요청 · CRAFT 에 fit 이 있는 요청은 PRODUCT_005 를 서비스가 낸다 — 진입은 모양만 본다
        assertThat(put("{\"version\":0,\"blocks\":[{\"type\":\"FIT\",\"title\":\"착용\"}]}", MemberRole.ADMIN)).hasStatusOk();
        assertThat(put("{\"version\":0,\"blocks\":[{\"type\":\"CRAFT\",\"title\":\"공정\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\"M\"}}]}",
            MemberRole.ADMIN)).hasStatusOk();
    }

    @ParameterizedTest
    @MethodSource("invalidBodies")
    @DisplayName("필드 검증은 서비스에 닿기 전에 400 과 정확한 코드다")
    void rejectsInvalidFields(String body, String code) {
        var result = put(body, MemberRole.ADMIN);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        verifyNoInteractions(contentBlocks);
    }

    static Stream<Arguments> invalidBodies() {
        return Stream.of(
            args("{\"blocks\":[]}", "PRODUCT_EDIT_101"),
            args("{\"version\":-1,\"blocks\":[]}", "PRODUCT_EDIT_101"),
            args("{\"version\":0}", "PRODUCT_EDIT_115"),
            args("{\"version\":0,\"blocks\":[" + String.join(",", Collections.nCopies(11, CRAFT)) + "]}", "PRODUCT_EDIT_115"),
            args("{\"version\":0,\"blocks\":[null]}", "PRODUCT_EDIT_115"),
            args("{\"version\":0,\"blocks\":[{\"title\":\"공정\"}]}", "PRODUCT_EDIT_116"),
            args(block("\"type\":\"CRAFT\",\"title\":\" \""), "PRODUCT_EDIT_117"),
            args(block("\"type\":\"CRAFT\""), "PRODUCT_EDIT_117"),
            args(block("\"type\":\"CRAFT\",\"title\":\"" + "가".repeat(61) + "\""), "PRODUCT_EDIT_117"),
            args(block("\"type\":\"CRAFT\",\"title\":\"탭\\t문자\""), "PRODUCT_EDIT_117"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"titleEn\":\"" + "a".repeat(61) + "\""), "PRODUCT_EDIT_118"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"bodyHtml\":\"" + "a".repeat(5001) + "\""), "PRODUCT_EDIT_119"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"bodyHtmlEn\":\"" + "a".repeat(5001) + "\""), "PRODUCT_EDIT_119"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"imageIds\":[\"1\",\"2\",\"3\",\"4\",\"5\"]"), "PRODUCT_EDIT_120"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"imageIds\":[\"0\"]"), "PRODUCT_EDIT_120"),
            args(block("\"type\":\"CRAFT\",\"title\":\"공정\",\"imageIds\":[null]"), "PRODUCT_EDIT_120"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"wornSize\":\"M\"}"), "PRODUCT_EDIT_121"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":99,\"wornSize\":\"M\"}"), "PRODUCT_EDIT_121"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":251,\"wornSize\":\"M\"}"), "PRODUCT_EDIT_121"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165}"), "PRODUCT_EDIT_122"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\" \"}"), "PRODUCT_EDIT_122"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\"" + "a".repeat(21) + "\"}"), "PRODUCT_EDIT_122"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\"M\",\"note\":\"" + "가".repeat(201) + "\"}"),
                "PRODUCT_EDIT_123"),
            args(block("\"type\":\"FIT\",\"title\":\"착용\",\"fit\":{\"modelHeightCm\":165,\"wornSize\":\"M\",\"noteEn\":\"" + "a".repeat(201) + "\"}"),
                "PRODUCT_EDIT_123"));
    }

    private static String block(String fields) {
        return "{\"version\":0,\"blocks\":[{" + fields + "}]}";
    }

    private static Arguments args(String body, String code) {
        return Arguments.of(body, code);
    }

    private static ProductContentBlocksAdminResponse response() {
        return ProductContentBlocksAdminResponse.builder().productId("7").version(4).contentBlocks(List.of()).sanitized(true).build();
    }

    private org.springframework.test.web.servlet.assertj.MvcTestResult put(String body, MemberRole role) {
        return mvc.put().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(body)
            .header(HttpHeaders.AUTHORIZATION, token(role)).exchange();
    }

    private static String token(MemberRole role) {
        return "Bearer " + TestTokens.issuer(java.time.Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
    }
}
