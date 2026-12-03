package com.commercefoundry;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.ResourceServerSmokeTestSupport;
import com.commercefoundry.security.support.TestServiceTokens;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;

/**
 * 인가 스모크 — security-core Resource Server 가 이 서비스에 실제로 걸렸는지 본다 ({@code security-guide.md} §5-3).
 * 원장 예약은 테스트용 월 한도와 기능 허용 목록을 사용한다.
 */
@TestPropertySource(properties = {
    // 테스트 설정으로 분리된 컨텍스트가 공용 H2 스키마를 삭제하지 않도록 DB 이름을 분리한다.
    "spring.datasource.url=jdbc:h2:mem:operations-ai-usage-security;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.ai.budget.monthly-usd=1",
    "operations.ai.internal.allowed-features.support-service=support-chat"
})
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
    void authorizedServiceCanReserveAndSettleOnce() throws Exception {
        String support = TestServiceTokens.bearer("support-service", "operations-service");
        var forbidden = postAiUsage(AI_RESERVATIONS, support, AI_RESERVATION_BODY.replace("support-chat", "unconfigured-chat"));
        assertThat(forbidden.getStatus()).isEqualTo(403);
        assertThat(forbidden.getContentAsString()).contains("AI_USAGE_010").doesNotContain("unconfigured-chat");

        var reservation = postAiUsage(AI_RESERVATIONS, support, AI_RESERVATION_BODY);
        assertThat(reservation.getStatus()).isEqualTo(200);
        assertThat(reservation.getHeader("Cache-Control")).isEqualTo("no-store");
        String callId = JsonPath.read(reservation.getContentAsString(), "$.dataBody.callId");
        assertThat(callId).matches("[1-9][0-9]*");

        String path = AI_RESERVATIONS + "/" + callId + "/settlement";
        var settled = postAiUsage(path, support, AI_SETTLEMENT_BODY);
        assertThat(settled.getStatus()).isEqualTo(200);
        assertThat(settled.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(JsonPath.<Boolean>read(settled.getContentAsString(), "$.dataBody.applied")).isTrue();

        var repeated = postAiUsage(path, support, AI_SETTLEMENT_BODY);
        var unknown = postAiUsage(AI_RESERVATIONS + "/1/settlement", support, AI_SETTLEMENT_BODY);
        assertThat(repeated.getStatus()).isEqualTo(200);
        assertThat(unknown.getStatus()).isEqualTo(200);
        assertThat(repeated.getContentAsString()).isEqualTo(unknown.getContentAsString());
        assertThat(JsonPath.<Boolean>read(repeated.getContentAsString(), "$.dataBody.applied")).isFalse();
    }

    private MockHttpServletResponse postAiUsage(String path, String token, String body) throws Exception {
        return perform(post(path).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
