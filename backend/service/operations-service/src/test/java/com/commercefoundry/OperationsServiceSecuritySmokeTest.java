package com.commercefoundry;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.ResourceServerSmokeTestSupport;
import com.commercefoundry.security.support.TestServiceTokens;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 인가 스모크 — security-core Resource Server 가 이 서비스에 실제로 걸렸는지 본다 ({@code security-guide.md} §5-3).
 * 기본 서비스 컨텍스트를 공유하고 원격 예약 기능의 기본 차단을 확인한다.
 */
class OperationsServiceSecuritySmokeTest extends ResourceServerSmokeTestSupport {

    private static final String AI_RESERVATIONS = "/internal/v1/ai-usage/reservations";
    private static final String AI_RESERVATION_BODY = """
        {"feature":"support-chat","requestedModel":"claude-opus-5-5","maxTokens":10,
         "inputChars":10,"imageCount":0,"structured":false,"provider":"anthropic"}
        """;
    private static final String AI_SETTLEMENT_BODY = """
        {"status":"NOT_SENT","elapsedMs":1}
        """;

    @Test
    void campaignPreviewUsesActualResourceServer() throws Exception {
        String path = "/api/v1/admin/campaigns/recipient-previews";
        assertThat(perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{}")).getStatus()).isEqualTo(401);
        assertThat(perform(post(path).header("Authorization", bearer(MemberRole.CUSTOMER))
            .contentType(MediaType.APPLICATION_JSON).content("{}")).getStatus()).isEqualTo(403);
        assertThat(perform(post(path).header("Authorization", bearer(MemberRole.ADMIN))
            .contentType(MediaType.APPLICATION_JSON).content("{}")).getStatus()).isEqualTo(400);
    }

    @Test
    void aiUsageWriteEndpointsRequireTheAllowedServiceToken() throws Exception {
        String settle = AI_RESERVATIONS + "/1/settlement";
        var reserveWithoutToken = perform(post(AI_RESERVATIONS).contentType(MediaType.APPLICATION_JSON).content(AI_RESERVATION_BODY));
        var settleWithoutToken = perform(post(settle).contentType(MediaType.APPLICATION_JSON).content(AI_SETTLEMENT_BODY));
        assertEnvelope(reserveWithoutToken, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(settleWithoutToken, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(postAiUsage(AI_RESERVATIONS, bearer(MemberRole.ADMIN), AI_RESERVATION_BODY), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(postAiUsage(settle, TestServiceTokens.bearer("support-service", "orders-service"), AI_SETTLEMENT_BODY),
            SecurityErrorCode.SERVICE_UNAUTHORIZED);

        String otherService = TestServiceTokens.bearer("product-service", "operations-service");
        assertEnvelope(postAiUsage(AI_RESERVATIONS, otherService, AI_RESERVATION_BODY), SecurityErrorCode.FORBIDDEN);
        assertEnvelope(postAiUsage(settle, otherService, AI_SETTLEMENT_BODY), SecurityErrorCode.FORBIDDEN);
    }

    @Test
    void aiUsageReservationsAreDeniedByDefault() throws Exception {
        String support = TestServiceTokens.bearer("support-service", "operations-service");
        var forbidden = postAiUsage(AI_RESERVATIONS, support, AI_RESERVATION_BODY);
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(forbidden.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(forbidden.getContentAsString()).contains("AI_USAGE_010").doesNotContain("support-chat");
    }

    @Test
    void dailySupportUsageRequiresTheAllowedServiceTokenInTheOperationsApplication() throws Exception {
        String path = "/internal/v1/ai-usage/support-faq/daily-costs";
        String from = "1980-01-01";
        String to = "1980-01-02";
        String asOf = "1980-01-02T00:00:00Z";
        assertEnvelope(perform(get(path).param("from", from).param("to", to).param("asOf", asOf)),
            SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(perform(get(path).param("from", from).param("to", to).param("asOf", asOf)
            .header("Authorization", TestServiceTokens.bearer("product-service", "operations-service"))),
            SecurityErrorCode.FORBIDDEN);
        var allowed = perform(get(path).param("from", from).param("to", to).param("asOf", asOf)
            .header("Authorization", TestServiceTokens.bearer("support-service", "operations-service")));
        assertThat(allowed.getStatus()).isEqualTo(200);
        assertThat(allowed.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    private MockHttpServletResponse postAiUsage(String path, String token, String body) throws Exception {
        return perform(post(path).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
