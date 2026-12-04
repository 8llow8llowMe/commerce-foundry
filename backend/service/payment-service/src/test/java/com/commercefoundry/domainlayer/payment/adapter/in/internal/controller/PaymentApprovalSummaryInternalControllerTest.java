package com.commercefoundry.domainlayer.payment.adapter.in.internal.controller;

import static com.commercefoundry.security.support.SecurityEnvelopeAssertions.assertEnvelope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.ManualRefundReconciliationInternalPresenter;
import com.commercefoundry.domainlayer.payment.adapter.in.internal.presenter.PaymentApprovalSummaryInternalPresenter;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationExternalRefundUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentManualNoRefundUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentCancellationVoidUseCase;
import com.commercefoundry.domainlayer.payment.application.port.in.PaymentInternalUseCase;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualRefundCandidateQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovalSummaryQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.ManualRefundCandidateQueryResult;
import com.commercefoundry.domainlayer.payment.application.port.out.query.PaymentApprovalSummaryQueryResult;
import com.commercefoundry.domainlayer.payment.application.service.ManualRefundReconciliationInternalFacade;
import com.commercefoundry.domainlayer.payment.application.service.PaymentApprovalSummaryInternalFacade;
import com.commercefoundry.domainlayer.payment.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentApprovalSummaryProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentMethod;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.json.JsonMapper;

@WebMvcTest({PaymentApprovalSummaryInternalController.class, PaymentInternalController.class, ManualRefundReconciliationInternalController.class})
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, PaymentApprovalSummaryInternalFacade.class, PaymentApprovalSummaryProcessor.class,
    PaymentApprovalSummaryInternalPresenter.class, ManualRefundReconciliationInternalPresenter.class, ManualRefundReconciliationInternalFacade.class,
    ManualRefundReconciliationProcessor.class})
class PaymentApprovalSummaryInternalControllerTest {
    private static final Instant FROM = Instant.parse("2024-12-15T00:00:00Z");
    private static final Instant TO = Instant.parse("2025-01-15T00:00:00Z");
    private static final String SELF = "payment-service";
    @Autowired MockMvcTester mvc;
    @MockitoBean PaymentApprovalSummaryQueryPort queryPort;
    @MockitoBean ManualRefundCandidateQueryPort manualRefundQueryPort;
    @MockitoBean PaymentInternalUseCase paymentInternalUseCase;
    @MockitoBean PaymentCancellationUseCase paymentCancellationUseCase;
    @MockitoBean PaymentCancellationVoidUseCase paymentCancellationVoidUseCase;
    @MockitoBean PaymentCancellationExternalRefundUseCase paymentCancellationExternalRefundUseCase;
    @MockitoBean PaymentManualNoRefundUseCase paymentManualNoRefundUseCase;

    @Test
    void operationsGetsOnlyAnonymousAggregateFieldsWithMoneyMetadataAndUtcEchoAt31Days() {
        given(queryPort.summarize(FROM, TO)).willReturn(List.of(
            new PaymentApprovalSummaryQueryResult(PaymentMethod.CARD, 2, Money.of(12345, CurrencyCode.USD))));
        var result = get(service("operations-service"), FROM.toString(), TO.toString());
        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.success").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("from", "to", "groups");
        assertThat(result).bodyJson().extractingPath("$.dataBody.from").isEqualTo(FROM.toString());
        assertThat(result).bodyJson().extractingPath("$.dataBody.to").isEqualTo(TO.toString());
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0]").asMap()
            .containsOnlyKeys("method", "approvalCount", "grossApprovedAmount");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].method.code").isEqualTo("CARD");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].approvalCount").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossApprovedAmount").asMap().containsOnlyKeys("amount", "currency");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossApprovedAmount.amount").asNumber().isEqualTo(12345);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossApprovedAmount.currency").isEqualTo("USD");
        verify(queryPort).summarize(FROM, TO);
        // The literal mapping wins over the existing /{paymentId} route.
        verifyNoInteractions(paymentInternalUseCase, paymentCancellationUseCase);
    }

    @Test
    void emptyResultIsAnArray() {
        given(queryPort.summarize(FROM, TO)).willReturn(List.of());
        var result = get(service("operations-service"), FROM.toString(), TO.toString());
        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups").asArray().isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"order-service", "auth-service", "product-service", "delivery-service"})
    void everyOtherServiceIsForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(get(service(caller), FROM.toString(), TO.toString()).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @EnumSource(MemberRole.class)
    void userTokensCannotReadInternalAggregate(MemberRole role) {
        String token = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(get(token, FROM.toString(), TO.toString()).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(queryPort);
    }

    @Test
    void anonymousIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(get(null, FROM.toString(), TO.toString()).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL|2025-01-15T00:00:00Z|PAYMENT_118|from",
        "broken|2025-01-15T00:00:00Z|PAYMENT_119|from",
        "2024-12-15T00:00:00Z|NULL|PAYMENT_120|to",
        "2024-12-15T00:00:00Z|broken|PAYMENT_121|to"
    }, delimiter = '|', nullValues = "NULL")
    void missingAndMalformedParametersHaveFieldCodes(String from, String to, String code, String field) {
        var result = get(service("operations-service"), from, to);
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2024-12-15T00:00:00Z", "2024-12-14T23:59:59Z", "2025-01-15T00:00:00.000000001Z"})
    void equalReversedAndOver31DayPeriodsFailBeforeQuery(String to) {
        var result = get(service("operations-service"), FROM.toString(), to);
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PAYMENT_122");
        verifyNoInteractions(queryPort);
    }

    @Test
    void overflowIsOneFailureEnvelopeWithNoPartialGroups() {
        given(queryPort.summarize(FROM, TO)).willThrow(new PaymentException(PaymentErrorCode.APPROVAL_SUMMARY_OVERFLOW));
        var result = get(service("operations-service"), FROM.toString(), TO.toString());
        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("PAYMENT_020");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private MvcTestResult get(String token, String from, String to) {
        var request = mvc.get().uri("/internal/v1/payments/approval-summary");
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        return request.exchange();
    }

    private static String service(String caller) {
        return TestServiceTokens.bearer(caller, SELF);
    }

    @Nested
    @ExtendWith(OutputCaptureExtension.class)
    class ManualRefundReconciliation {
        private static final String PATH = "/internal/v1/manual-refund-reconciliations/candidates";
        private static final long FIRST_CLAIM = 9_007_199_254_740_993L;
        private static final long UPPER_CLAIM = FIRST_CLAIM + 1;
        private static final long PAYMENT_ID = UPPER_CLAIM + 1;
        private static final JsonMapper JSON = JsonMapper.builder().build();

        @Autowired MockMvc mockMvc;

        @Test
        void orderReceivesOnlyCandidateFactsAndStringCursorsWithNoStore() throws Exception {
            when(manualRefundQueryPort.findUpperClaimId()).thenReturn(UPPER_CLAIM);
            when(manualRefundQueryPort.findCandidates(0L, UPPER_CLAIM, 2)).thenReturn(List.of(
                new ManualRefundCandidateQueryResult(FIRST_CLAIM, PAYMENT_ID, Status.EXTERNAL_PG_REFUNDED),
                new ManualRefundCandidateQueryResult(UPPER_CLAIM, PAYMENT_ID, Status.OFF_PG_REFUNDED)
            ));

            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", orderToken()).param("size", "1"))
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
            when(manualRefundQueryPort.findUpperClaimId()).thenReturn(UPPER_CLAIM);
            when(manualRefundQueryPort.findCandidates(0L, UPPER_CLAIM, 101)).thenReturn(List.of(
                new ManualRefundCandidateQueryResult(UPPER_CLAIM, PAYMENT_ID, Status.OFF_PG_REFUNDED)
            ));

            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", orderToken()))
                .andExpect(status().isOk()).andReturn().getResponse();
            var body = JSON.readTree(response.getContentAsString()).get("dataBody");
            assertThat(body.get("nextAfterClaimId").isNull()).isTrue();
            assertThat(body.get("items").get(0).get("status").asText()).isEqualTo("OFF_PG_REFUNDED");
            verify(manualRefundQueryPort).findCandidates(0L, UPPER_CLAIM, 101);
        }

        @Test
        void otherServiceUserAndUnauthenticatedRequestsNeverQueryTheLedger() throws Exception {
            assertEnvelope(mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", TestServiceTokens.bearer("operations-service", "payment-service")))
                .andReturn().getResponse(), SecurityErrorCode.FORBIDDEN);
            assertEnvelope(mockMvc.perform(MockMvcRequestBuilders.get(PATH)).andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
            assertEnvelope(mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", TestServiceTokens.bearer("order-service", "operations-service")))
                .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
            String user = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
            assertEnvelope(mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", "Bearer " + user))
                .andReturn().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
            verifyNoInteractions(manualRefundQueryPort);
        }

        @ParameterizedTest
        @CsvSource({
            "size,0,PAYMENT_117", "size,101,PAYMENT_117", "afterClaimId,-1,PAYMENT_125", "upperClaimId,-1,PAYMENT_126",
            "afterClaimId,1,PAYMENT_127", "afterClaimId,9223372036854775808,PAYMENT_198", "upperClaimId,invalid,PAYMENT_198"
        })
        void malformedOrInvalidParametersAreRejectedWithoutReadingLedger(String field, String value, String code) throws Exception {
            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", orderToken()).param(field, value))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
            assertThat(response.getContentAsString()).contains(code);
            verifyNoInteractions(manualRefundQueryPort);
        }

        @Test
        void afterAboveExplicitUpperIsRejected() throws Exception {
            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", orderToken()).param("afterClaimId", "2").param("upperClaimId", "1"))
                .andExpect(status().isBadRequest()).andReturn().getResponse();
            assertThat(response.getContentAsString()).contains("PAYMENT_127");
            verifyNoInteractions(manualRefundQueryPort);
        }

        @Test
        void ledgerFailureReturnsSafe503WithoutOriginalCause(CapturedOutput output) throws Exception {
            String sentinel = "synthetic-private-refund-detail";
            when(manualRefundQueryPort.findCandidates(1L, 2L, 101)).thenThrow(new DataAccessResourceFailureException(sentinel));

            var response = mockMvc.perform(MockMvcRequestBuilders.get(PATH).header("Authorization", orderToken()).param("afterClaimId", "1").param("upperClaimId", "2"))
                .andExpect(status().isServiceUnavailable()).andReturn().getResponse();
            assertThat(response.getContentAsString()).contains("PAYMENT_021").doesNotContain(sentinel);
            assertThat(output.getAll()).contains("PAYMENT_021", "DataAccessResourceFailureException").doesNotContain(sentinel);
        }

        private static String orderToken() {
            return TestServiceTokens.bearer("order-service", "payment-service");
        }
    }
}
