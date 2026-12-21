package com.commercefoundry.domainlayer.paymentobservation;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentUnknownCandidatePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Candidate;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates.Cursor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownReason;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 결과 미확정 결제 후보 internal API (#224) — 실제 JWT 체인 · 호출자 제한 · 필드 한정 · no-store · 오류 코드 · 원문 비노출. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PaymentUnknownCandidateWebTest {

    static final String PATH = "/internal/v1/payment-observations/unknown-candidates";
    static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired MockMvc mvc;
    @MockitoBean PaymentUnknownCandidatePort port;

    @Test
    void operationsReceivesOnlyIdTimestampAndFixedReasonWithNoStoreAndTruncation() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(90));
        Instant first = from.plusNanos(1_000);
        when(port.findUnknownCandidates(from, cutoff, 3, null)).thenReturn(List.of(
            new Candidate(9_200_000_000_000_000_001L, first, PaymentUnknownReason.MANUAL_REVIEW),
            new Candidate(9_200_000_000_000_000_002L, first, PaymentUnknownReason.TIMEOUT),
            new Candidate(9_200_000_000_000_000_003L, first.plusSeconds(1), PaymentUnknownReason.CONTRACT)));

        MockHttpServletResponse response = mvc.perform(operations(from, cutoff, "2")).andExpect(status().isOk()).andReturn().getResponse();

        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        String json = response.getContentAsString();
        JsonNode body = JSON.readTree(json).get("dataBody");
        assertThat(fields(body)).containsExactlyInAnyOrder("candidates", "truncated");
        assertThat(body.get("truncated").asBoolean()).isTrue();
        JsonNode candidates = body.get("candidates");
        assertThat(candidates.size()).isEqualTo(2);
        for (JsonNode candidate : candidates) {
            assertThat(fields(candidate)).containsExactlyInAnyOrder("paymentId", "approvalStartedAt", "unknownReason");
            assertThat(candidate.get("paymentId").isString()).isTrue();
            assertThat(Instant.parse(candidate.get("approvalStartedAt").asString())).isEqualTo(first);
        }
        assertThat(candidates.get(0).get("paymentId").asString()).isEqualTo("9200000000000000001");
        assertThat(candidates.get(0).get("unknownReason").asString()).isEqualTo("MANUAL_REVIEW");
        assertThat(candidates.get(1).get("paymentId").asString()).isEqualTo("9200000000000000002");
        assertThat(candidates.get(1).get("unknownReason").asString()).isEqualTo("TIMEOUT");
        assertThat(json).doesNotContain("9200000000000000003", "paymentKey", "amount", "orderId", "memberId", "pgOrderId", "sentinel");
    }

    @Test
    void emptyResultIsSuccessWithEmptyListAndBoundaryParametersAreAccepted() throws Exception {
        Instant cutoff = now();
        Instant from = cutoff.minus(Duration.ofDays(366));
        when(port.findUnknownCandidates(from, cutoff, 51, null)).thenReturn(List.of());
        String json = mvc.perform(operations(from, cutoff, "50")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode body = JSON.readTree(json).get("dataBody");
        assertThat(body.get("candidates").isArray()).isTrue();
        assertThat(body.get("candidates").size()).isZero();
        assertThat(body.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void aCursorAtTheInclusiveStartUsesTheSameResponseAndLimitPlusOne() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(1));
        long afterId = 9_200_000_000_000_000_001L;
        when(port.findUnknownCandidates(from, cutoff, 2, new Cursor(from, afterId)))
            .thenReturn(List.of(new Candidate(afterId + 1, from, PaymentUnknownReason.TIMEOUT)));

        var response = mvc.perform(operations(from, cutoff, "1")
            .param("afterApprovalStartedAt", from.toString()).param("afterPaymentId", Long.toString(afterId)))
            .andExpect(status().isOk()).andReturn().getResponse();

        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode body = JSON.readTree(response.getContentAsString()).get("dataBody");
        assertThat(fields(body)).containsExactlyInAnyOrder("candidates", "truncated");
        assertThat(body.get("truncated").asBoolean()).isFalse();
        assertThat(body.get("candidates").get(0).get("paymentId").asString()).isEqualTo(Long.toString(afterId + 1));
    }

    @Test
    void cursorPairAndRangeErrorsUseTheExistingQueryErrorWithoutQuerying() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(1));
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", from.toString()))
            .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterPaymentId", "1"))
            .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", ""))
            .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterPaymentId", ""))
            .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", "").param("afterPaymentId", ""))
            .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        for (var outside : List.of(from.minusNanos(1_000), cutoff, from.plusNanos(1))) {
            assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", outside.toString()).param("afterPaymentId", "1"))
                .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        }
        for (var invalidId : List.of("0", "-1")) {
            assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", from.toString()).param("afterPaymentId", invalidId))
                .andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        }
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", from.toString()).param("afterPaymentId", "not-a-long"))
            .andReturn().getResponse(), 400, "PAYMENT_198");
        assertFailure(mvc.perform(operations(from, cutoff, "10").param("afterApprovalStartedAt", "not-a-time").param("afterPaymentId", "1"))
            .andReturn().getResponse(), 400, "PAYMENT_198");
        verify(port, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void rangeErrorsReturnPaymentObservation101WithoutQuerying() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(1));
        assertFailure(mvc.perform(operations(cutoff, cutoff, "10")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(cutoff, from, "10")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, now().plus(Duration.ofHours(1)), "10")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(cutoff.minus(Duration.ofDays(366)).minusNanos(1_000), cutoff, "10")).andReturn().getResponse(), 400,
            "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from.plusNanos(1), cutoff, "10")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "0")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        assertFailure(mvc.perform(operations(from, cutoff, "51")).andReturn().getResponse(), 400, "PAYMENT_OBSERVATION_101");
        verify(port, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void bindingErrorsUseServiceWideFormatAndRequiredCodes() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        String token = bearer("operations-service", "payment-service");
        assertFailure(mvc.perform(get(PATH).param("fromInclusive", "not-a-time").param("cutoffExclusive", cutoff.toString()).param("limit", "10")
            .header("Authorization", token)).andReturn().getResponse(), 400, "PAYMENT_198");
        assertFailure(mvc.perform(get(PATH).param("fromInclusive", cutoff.minusSeconds(60).toString()).param("cutoffExclusive", cutoff.toString())
            .param("limit", "ten").header("Authorization", token)).andReturn().getResponse(), 400, "PAYMENT_198");
        assertFailure(mvc.perform(get(PATH).param("cutoffExclusive", cutoff.toString()).param("limit", "10")
            .header("Authorization", token)).andReturn().getResponse(), 400, "PAYMENT_199");
        assertFailure(mvc.perform(get(PATH).param("fromInclusive", cutoff.minusSeconds(60).toString()).param("cutoffExclusive", cutoff.toString())
            .header("Authorization", token)).andReturn().getResponse(), 400, "PAYMENT_199");
        verify(port, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void realSecurityChainRejectsOtherServicesAndMissingInvalidWrongAudienceOrUserTokens() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(1));
        assertEnvelope(mvc.perform(request(from, cutoff, "10").header("Authorization", bearer("order-service", "payment-service")))
            .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        assertEnvelope(mvc.perform(request(from, cutoff, "10")).andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(mvc.perform(request(from, cutoff, "10").header("Authorization", "Bearer malformed"))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(mvc.perform(request(from, cutoff, "10").header("Authorization", bearer("operations-service", "order-service")))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        for (MemberRole role : MemberRole.values()) {
            String user = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            assertEnvelope(mvc.perform(request(from, cutoff, "10").header("Authorization", "Bearer " + user))
                .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        // 순서: 바인딩 오류(인자 해석)는 인가 판정보다 먼저, 범위 오류(Facade)는 인가 판정 뒤다.
        assertFailure(mvc.perform(request(from, cutoff, "ten").header("Authorization", bearer("order-service", "payment-service")))
            .andReturn().getResponse(), 400, "PAYMENT_198");
        assertEnvelope(mvc.perform(request(cutoff, from, "10").header("Authorization", bearer("order-service", "payment-service")))
            .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        assertEnvelope(mvc.perform(request(from, cutoff, "10").param("afterApprovalStartedAt", "").param("afterPaymentId", "")
            .header("Authorization", bearer("order-service", "payment-service"))).andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        verify(port, never()).findUnknownCandidates(any(), any(), anyInt(), any());
    }

    @Test
    void dataFailureReturnsSafe503WithoutOriginalCauseInResponseOrLogs(CapturedOutput output) throws Exception {
        String sentinel = "sentinel-private-payment-key-order-SQL";
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofDays(1));
        when(port.findUnknownCandidates(from, cutoff, 11, null)).thenThrow(new DataAccessResourceFailureException(sentinel));
        var response = mvc.perform(operations(from, cutoff, "10")).andExpect(status().isServiceUnavailable()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("PAYMENT_OBSERVATION_001").doesNotContain(sentinel);
        assertThat(output.getAll()).contains("PAYMENT_OBSERVATION_001", "DataAccessResourceFailureException").doesNotContain(sentinel);
    }

    private static void assertFailure(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(JSON.readTree(response.getContentAsString()).toString()).contains(code);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static MockHttpServletRequestBuilder request(Instant from, Instant cutoff, String limit) {
        return get(PATH).param("fromInclusive", from.toString()).param("cutoffExclusive", cutoff.toString()).param("limit", limit);
    }

    private static MockHttpServletRequestBuilder operations(Instant from, Instant cutoff, String limit) {
        return request(from, cutoff, limit).header("Authorization", bearer("operations-service", "payment-service"));
    }

    private static List<String> fields(JsonNode node) {
        List<String> fields = new ArrayList<>();
        node.propertyNames().forEach(fields::add);
        return fields;
    }

    private static String bearer(String caller, String audience) {
        return TestServiceTokens.bearer(caller, audience);
    }
}
