package com.commercefoundry.domainlayer.paymentobservation;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovalOutcomePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes.CurrencyOutcome;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 결제 승인 결과 집계 internal API (#224) — 실제 JWT 체인 · 호출자 제한 · 필드 한정 · no-store · 오류 코드 · 원문 비노출 · 읽기 전용 트랜잭션. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class PaymentApprovalOutcomeWebTest {

    static final String PATH = "/internal/v1/payment-observations/approval-outcomes";
    static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired MockMvc mvc;
    @MockitoBean PaymentApprovalOutcomePort port;

    @Test
    void operationsReceivesOnlyCurrencyCountsAndLastFailureWithNoStoreInReadOnlyTransaction() throws Exception {
        Instant cutoff = now().minus(Duration.ofMinutes(1));
        Instant from = cutoff.minus(Duration.ofHours(1));
        Instant lastFailure = from.plusNanos(1_000);
        var readOnly = new AtomicBoolean();
        when(port.countOutcomesByCurrency(from, cutoff)).thenAnswer(invocation -> {
            readOnly.set(TransactionSynchronizationManager.isActualTransactionActive() && TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return List.of(new CurrencyOutcome(CurrencyCode.KRW, 3, 12, lastFailure), new CurrencyOutcome(CurrencyCode.USD, 0, 1, null));
        });

        MockHttpServletResponse response = mvc.perform(operations(from, cutoff)).andExpect(status().isOk()).andReturn().getResponse();

        assertThat(readOnly).isTrue();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        JsonNode body = JSON.readTree(response.getContentAsString()).get("dataBody");
        assertThat(fields(body)).containsExactly("currencies");
        JsonNode currencies = body.get("currencies");
        assertThat(currencies.size()).isEqualTo(2);
        for (JsonNode currency : currencies) {
            assertThat(fields(currency)).containsExactlyInAnyOrder("currency", "failedOrderCount", "approvedOrderCount", "lastFailedAttemptAt");
            assertThat(currency.get("failedOrderCount").isIntegralNumber()).isTrue();
            assertThat(currency.get("approvedOrderCount").isIntegralNumber()).isTrue();
        }
        assertThat(currencies.get(0).get("currency").asString()).isEqualTo("KRW");
        assertThat(currencies.get(0).get("failedOrderCount").asLong()).isEqualTo(3);
        assertThat(currencies.get(0).get("approvedOrderCount").asLong()).isEqualTo(12);
        assertThat(Instant.parse(currencies.get(0).get("lastFailedAttemptAt").asString())).isEqualTo(lastFailure);
        assertThat(currencies.get(1).get("currency").asString()).isEqualTo("USD");
        assertThat(currencies.get(1).get("failedOrderCount").asLong()).isZero();
        assertThat(currencies.get(1).get("lastFailedAttemptAt").isNull()).isTrue();
    }

    @Test
    void emptyResultIsSuccessWithEmptyListForTheLongestWindowEndingNow() throws Exception {
        Instant cutoff = now();
        Instant from = cutoff.minus(Duration.ofHours(24));
        when(port.countOutcomesByCurrency(from, cutoff)).thenReturn(List.of());
        String json = mvc.perform(operations(from, cutoff)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode currencies = JSON.readTree(json).get("dataBody").get("currencies");
        assertThat(currencies.isArray()).isTrue();
        assertThat(currencies.size()).isZero();
        verify(port).countOutcomesByCurrency(from, cutoff);
    }

    @Test
    void rangeErrorsReturnPaymentObservation102WithoutQueryingOrEchoingInput() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofHours(1));
        assertRangeError(cutoff, cutoff);
        assertRangeError(cutoff, from);
        assertRangeError(from, now().plus(Duration.ofHours(1)));
        assertRangeError(cutoff.minus(Duration.ofHours(24)).minusNanos(1_000), cutoff);
        assertRangeError(from.plusNanos(1), cutoff);
        assertRangeError(from, cutoff.plusNanos(1));
        assertRangeError(Instant.EPOCH.minusNanos(1_000), Instant.EPOCH.plusSeconds(1));
        verify(port, never()).countOutcomesByCurrency(any(), any());
    }

    @Test
    void bindingErrorsUseServiceWideFormatAndRequiredCodes() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        String from = cutoff.minusSeconds(60).toString();
        String token = bearer("operations-service", "payment-service");
        var malformed = mvc.perform(get(PATH).param("fromInclusive", "sentinel-not-a-time").param("cutoffExclusive", cutoff.toString())
            .header("Authorization", token)).andReturn().getResponse();
        assertFailure(malformed, 400, "PAYMENT_198");
        assertThat(malformed.getContentAsString()).doesNotContain("sentinel");
        assertFailure(mvc.perform(get(PATH).param("fromInclusive", from).param("cutoffExclusive", "not-a-time")
            .header("Authorization", token)).andReturn().getResponse(), 400, "PAYMENT_198");
        assertFailure(mvc.perform(get(PATH).param("cutoffExclusive", cutoff.toString()).header("Authorization", token))
            .andReturn().getResponse(), 400, "PAYMENT_199");
        assertFailure(mvc.perform(get(PATH).param("fromInclusive", from).header("Authorization", token))
            .andReturn().getResponse(), 400, "PAYMENT_199");
        verify(port, never()).countOutcomesByCurrency(any(), any());
    }

    @Test
    void realSecurityChainRejectsOtherServicesAndMissingInvalidWrongAudienceOrUserTokens() throws Exception {
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofHours(1));
        assertEnvelope(mvc.perform(request(from, cutoff).header("Authorization", bearer("order-service", "payment-service")))
            .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        assertEnvelope(mvc.perform(request(from, cutoff)).andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(mvc.perform(request(from, cutoff).header("Authorization", "Bearer malformed"))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(mvc.perform(request(from, cutoff).header("Authorization", bearer("operations-service", "order-service")))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        for (MemberRole role : MemberRole.values()) {
            String user = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
            assertEnvelope(mvc.perform(request(from, cutoff).header("Authorization", "Bearer " + user))
                .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        // 범위 오류(Facade)는 인가 판정 뒤다.
        assertEnvelope(mvc.perform(request(cutoff, from).header("Authorization", bearer("order-service", "payment-service")))
            .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        verify(port, never()).countOutcomesByCurrency(any(), any());
    }

    @Test
    void dataFailureReturnsSafe503WithoutOriginalCauseInResponseOrLogs(CapturedOutput output) throws Exception {
        String sentinel = "sentinel-private-payment-key-order-SQL";
        Instant cutoff = now().minus(Duration.ofHours(1));
        Instant from = cutoff.minus(Duration.ofHours(1));
        when(port.countOutcomesByCurrency(from, cutoff)).thenThrow(new DataAccessResourceFailureException(sentinel));
        var response = mvc.perform(operations(from, cutoff)).andExpect(status().isServiceUnavailable()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("PAYMENT_OBSERVATION_001").doesNotContain(sentinel);
        assertThat(output.getAll()).contains("PAYMENT_OBSERVATION_001", "DataAccessResourceFailureException").doesNotContain(sentinel);
    }

    private void assertRangeError(Instant from, Instant cutoff) throws Exception {
        var response = mvc.perform(operations(from, cutoff)).andReturn().getResponse();
        assertFailure(response, 400, "PAYMENT_OBSERVATION_102");
        assertThat(response.getContentAsString()).doesNotContain(from.toString(), cutoff.toString());
    }

    private static void assertFailure(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(JSON.readTree(response.getContentAsString()).toString()).contains(code);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static MockHttpServletRequestBuilder request(Instant from, Instant cutoff) {
        return get(PATH).param("fromInclusive", from.toString()).param("cutoffExclusive", cutoff.toString());
    }

    private static MockHttpServletRequestBuilder operations(Instant from, Instant cutoff) {
        return request(from, cutoff).header("Authorization", bearer("operations-service", "payment-service"));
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
