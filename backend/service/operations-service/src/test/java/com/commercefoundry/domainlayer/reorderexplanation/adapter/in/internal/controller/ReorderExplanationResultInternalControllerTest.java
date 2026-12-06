package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse.Item;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.in.ReorderExplanationResultInternalUseCase;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ReorderExplanationResultInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class})
class ReorderExplanationResultInternalControllerTest {

    private static final String PATH = "/internal/v1/reorder-explanations/results";
    private static final String CALCULATED_AT = "2026-11-29T00:00:00.123456Z";
    private static final String GENERATED_AT = "2026-11-29T00:01:00.123456Z";
    private static final String SKU_ID = "9007199254740993";
    private static final String EXPLANATION = "최근 판매 흐름과 재고를 함께 확인하세요.";

    @Autowired private MockMvcTester mvc;
    @MockitoBean private ReorderExplanationResultInternalUseCase useCase;

    @Test
    void productCallerReceivesTheRequestedGenerationAndPlainTextWithNoStore() {
        var query = new ReorderExplanationResultQuery(List.of(Long.parseLong(SKU_ID)), Instant.parse(CALCULATED_AT), 7);
        given(useCase.find(query)).willReturn(new ReorderExplanationResultResponse(CALCULATED_AT, List.of(new Item(SKU_ID, EXPLANATION, GENERATED_AT))));

        var result = request("product-service", body("[" + SKU_ID + "]", "\"" + CALCULATED_AT + "\"", "7"));

        assertThat(result).hasStatus(200).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.calculatedAt").isEqualTo(CALCULATED_AT);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].skuId").isEqualTo(SKU_ID);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].explanation").isEqualTo(EXPLANATION);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].generatedAt").isEqualTo(GENERATED_AT);
    }

    @Test
    void otherServiceAndAnonymousCallerAreDenied() {
        String valid = body("[1]", "\"" + CALCULATED_AT + "\"", "7");
        assertThat(request("order-service", valid)).hasStatus(403);
        assertThat(mvc.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).content(valid).exchange()).hasStatus(401);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "null", "[]", "[1,1]", "[0]", "[-1]", "[null]", "[true]", "[\"1\"]", "[1.0]", "[1e0]", "[9223372036854775808]"})
    void badSkuIdsAreRejected(String skuIds) {
        assertInvalid(body(skuIds, "\"" + CALCULATED_AT + "\"", "7"));
    }

    @Test
    void overOneHundredIdsAreRejected() {
        String ids = LongStream.rangeClosed(1, 101).mapToObj(Long::toString).collect(Collectors.joining(",", "[", "]"));
        assertInvalid(body(ids, "\"" + CALCULATED_AT + "\"", "7"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1.0", "\"7\"", "null"})
    void badRequesterIsRejected(String requester) {
        assertInvalid(body("[1]", "\"" + CALCULATED_AT + "\"", requester));
    }

    @ParameterizedTest
    @ValueSource(strings = {"123456", "\"bad\"", "\"2026-11-29T00:00:00.123456001Z\"", "null"})
    void badGenerationIsRejected(String generation) {
        assertInvalid(body("[1]", generation, "7"));
    }

    @Test
    void malformedJsonUsesTheFeatureErrorEnvelope() {
        assertInvalid("{");
    }

    private void assertInvalid(String content) {
        var result = request("product-service", content);
        assertThat(result).hasStatus(400).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("REORDER_EXPLANATION_100");
        verifyNoInteractions(useCase);
    }

    private static String body(String skuIds, String calculatedAt, String requestedByMemberId) {
        return """
            {"skuIds":%s,"calculatedAt":%s,"requestedByMemberId":%s}
            """.formatted(skuIds, calculatedAt, requestedByMemberId);
    }

    private MvcTestResult request(String caller, String content) {
        return mvc.post().uri(PATH).header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(caller, "operations-service"))
            .contentType(MediaType.APPLICATION_JSON).content(content).exchange();
    }
}
