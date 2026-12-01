package com.commercefoundry.domainlayer.payment.adapter.in.internal.controller;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.payment.application.port.out.ManualRefundCandidateQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.ManualRefundCandidateQueryResult;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class ManualRefundReconciliationWebTest {

    private static final String PATH = "/internal/v1/manual-refund-reconciliations/candidates";
    private static final long FIRST_CLAIM = 9_007_199_254_740_993L;
    private static final long UPPER_CLAIM = FIRST_CLAIM + 1;
    private static final long PAYMENT_ID = UPPER_CLAIM + 1;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired MockMvc mvc;
    @MockitoBean ManualRefundCandidateQueryPort queryPort;

    @Test
    void orderReceivesOnlyCandidateFactsAndStringCursorsWithNoStore() throws Exception {
        when(queryPort.findUpperClaimId()).thenReturn(UPPER_CLAIM);
        when(queryPort.findCandidates(0L, UPPER_CLAIM, 2)).thenReturn(List.of(
            new ManualRefundCandidateQueryResult(FIRST_CLAIM, PAYMENT_ID, Status.EXTERNAL_PG_REFUNDED),
            new ManualRefundCandidateQueryResult(UPPER_CLAIM, PAYMENT_ID, Status.OFF_PG_REFUNDED)
        ));

        var response = mvc.perform(get(PATH).header("Authorization", orderToken()).param("size", "1"))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        var envelope = JSON.readTree(response.getContentAsString());
        assertThat(envelope.get("dataHeader").get("success").asBoolean()).isTrue();
        var body = envelope.get("dataBody");
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("upperClaimId", "nextAfterClaimId", "items");
        assertThat(body.get("upperClaimId").isString()).isTrue();
        assertThat(body.get("upperClaimId").asText()).isEqualTo(Long.toString(UPPER_CLAIM));
        assertThat(body.get("nextAfterClaimId").isString()).isTrue();
        assertThat(body.get("nextAfterClaimId").asText()).isEqualTo(Long.toString(FIRST_CLAIM));
        assertThat(body.get("items").size()).isEqualTo(1);
        var item = body.get("items").get(0);
        assertThat(item.propertyNames()).containsExactlyInAnyOrder("claimId", "paymentId", "status");
        assertThat(item.get("claimId").isString()).isTrue();
        assertThat(item.get("claimId").asText()).isEqualTo(Long.toString(FIRST_CLAIM));
        assertThat(item.get("paymentId").isString()).isTrue();
        assertThat(item.get("paymentId").asText()).isEqualTo(Long.toString(PAYMENT_ID));
        assertThat(item.get("status").asText()).isEqualTo("EXTERNAL_PG_REFUNDED");
    }

    @Test
    void omittedSizeDefaultsToOneHundredAndCompletedPageHasNullCursor() throws Exception {
        when(queryPort.findUpperClaimId()).thenReturn(UPPER_CLAIM);
        when(queryPort.findCandidates(0L, UPPER_CLAIM, 101)).thenReturn(List.of(
            new ManualRefundCandidateQueryResult(UPPER_CLAIM, PAYMENT_ID, Status.OFF_PG_REFUNDED)
        ));

        var response = mvc.perform(get(PATH).header("Authorization", orderToken()))
            .andExpect(status().isOk()).andReturn().getResponse();
        var body = JSON.readTree(response.getContentAsString()).get("dataBody");
        assertThat(body.get("nextAfterClaimId").isNull()).isTrue();
        assertThat(body.get("items").get(0).get("status").asText()).isEqualTo("OFF_PG_REFUNDED");
        verify(queryPort).findCandidates(0L, UPPER_CLAIM, 101);
    }

    @Test
    void otherServiceUserAndUnauthenticatedRequestsNeverQueryTheLedger() throws Exception {
        assertEnvelope(mvc.perform(get(PATH).header("Authorization", TestServiceTokens.bearer("operations-service", "payment-service")))
            .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
        assertEnvelope(mvc.perform(get(PATH)).andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertEnvelope(mvc.perform(get(PATH).header("Authorization", TestServiceTokens.bearer("order-service", "operations-service")))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String user = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        assertEnvelope(mvc.perform(get(PATH).header("Authorization", "Bearer " + user))
            .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({
        "size,0,PAYMENT_117", "size,101,PAYMENT_117", "afterClaimId,-1,PAYMENT_125", "upperClaimId,-1,PAYMENT_126",
        "afterClaimId,1,PAYMENT_127", "afterClaimId,9223372036854775808,PAYMENT_198", "upperClaimId,invalid,PAYMENT_198"
    })
    void malformedOrInvalidParametersAreRejectedWithoutReadingLedger(String field, String value, String code) throws Exception {
        var response = mvc.perform(get(PATH).header("Authorization", orderToken()).param(field, value))
            .andExpect(status().isBadRequest()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains(code);
        verifyNoInteractions(queryPort);
    }

    @Test
    void afterAboveExplicitUpperIsRejected() throws Exception {
        var response = mvc.perform(get(PATH).header("Authorization", orderToken()).param("afterClaimId", "2").param("upperClaimId", "1"))
            .andExpect(status().isBadRequest()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("PAYMENT_127");
        verifyNoInteractions(queryPort);
    }

    @Test
    void ledgerFailureReturnsSafe503WithoutOriginalCause(CapturedOutput output) throws Exception {
        String sentinel = "synthetic-private-refund-detail";
        when(queryPort.findCandidates(1L, 2L, 101)).thenThrow(new DataAccessResourceFailureException(sentinel));

        var response = mvc.perform(get(PATH).header("Authorization", orderToken()).param("afterClaimId", "1").param("upperClaimId", "2"))
            .andExpect(status().isServiceUnavailable()).andReturn().getResponse();
        assertThat(response.getContentAsString()).contains("PAYMENT_021").doesNotContain(sentinel);
        assertThat(output.getAll()).contains("PAYMENT_021", "DataAccessResourceFailureException").doesNotContain(sentinel);
    }

    private static String orderToken() {
        return TestServiceTokens.bearer("order-service", "payment-service");
    }
}
