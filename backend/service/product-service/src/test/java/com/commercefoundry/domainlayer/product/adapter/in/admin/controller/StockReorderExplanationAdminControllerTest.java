package com.commercefoundry.domainlayer.product.adapter.in.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.adapter.in.admin.dto.response.StockReorderExplanationResponse;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderExplanationAdminUseCase;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(StockReorderExplanationAdminController.class)
@Import({ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class})
class StockReorderExplanationAdminControllerTest {

    private static final String REQUEST = """
        {"skuId":"4611686018427387904","calculatedAt":"2026-12-04T00:00:00.123456Z"}
        """;

    @Autowired private MockMvcTester mvc;
    @MockitoBean private StockReorderExplanationAdminUseCase useCase;

    @Test
    void sendsAuthenticatedRequesterAndReturnsOnlyStringJobId() {
        given(useCase.request(4611686018427387904L, Instant.parse("2026-12-04T00:00:00.123456Z"), TestTokens.MEMBER_ID))
            .willReturn(new StockReorderExplanationResponse("4611686018427387905"));

        var response = post(MemberRole.ADMIN, REQUEST);

        assertThat(response).hasStatus(HttpStatus.ACCEPTED);
        assertThat(response).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("jobId")
            .containsEntry("jobId", "4611686018427387905");
        assertThat(response.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }

    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"MANAGER", "STAFF", "CUSTOMER"})
    void requiresInventoryManagementAndRead(MemberRole role) {
        SecurityEnvelopeAssertions.assertEnvelope(post(role, REQUEST).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    void rejectsAnonymousRequester() {
        SecurityEnvelopeAssertions.assertEnvelope(post(null, REQUEST).getResponse(), SecurityErrorCode.UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"skuId\":\"9223372036854775808\",\"calculatedAt\":\"2026-12-04T00:00:00Z\"}",
        "{\"skuId\":1,\"calculatedAt\":\"2026-12-04T00:00:00Z\"}",
        "{\"skuId\":\"1\",\"calculatedAt\":\"2026-12-04T00:00:00.123456789Z\"}",
        "{\"skuId\":\"1\",\"calculatedAt\":1796342400}",
        "{\"skuId\":\"1\"}",
        "{\"calculatedAt\":\"2026-12-04T00:00:00Z\"}"
    })
    void rejectsInvalidIdentityAndMissingGeneration(String body) {
        assertThat(post(MemberRole.ADMIN, body)).hasStatus(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(useCase);
    }

    private MvcTestResult post(MemberRole role, String body) {
        var request = mvc.post().uri(StockReorderExplanationAdminController.PATH)
            .contentType(MediaType.APPLICATION_JSON).content(body);
        if (role != null) {
            var token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return request.exchange();
    }
}
