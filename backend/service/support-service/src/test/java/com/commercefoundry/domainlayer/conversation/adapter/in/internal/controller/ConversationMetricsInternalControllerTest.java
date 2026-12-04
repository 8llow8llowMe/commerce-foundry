package com.commercefoundry.domainlayer.conversation.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationMetricsInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort.ReceiptQueryResult;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort.TerminalQueryResult;
import com.commercefoundry.domainlayer.conversation.application.service.ConversationMetricsInternalFacade;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@WebMvcTest(ConversationMetricsInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, JwtVerificationPropertiesConfig.class,
    ConversationMetricsInternalFacade.class, ConversationMetricsProcessor.class, ConversationMetricsInternalPresenter.class
})
class ConversationMetricsInternalControllerTest {
    private static final String PATH = "/internal/v1/support/metrics";
    private static final String OPERATIONS = "operations-service";
    private static final String SUPPORT = "support-service";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-02T00:00:00Z");
    private static final Instant AS_OF = Instant.parse("2026-12-03T00:00:00Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean ConversationMetricsReadPort readPort;

    @Test
    void returnsObservedMetricsForOperationsWithoutTreatingCandidatesAsAiResolutions() {
        given(readPort.countReceipts(FROM, TO, AS_OF)).willReturn(new ReceiptQueryResult(3, 2));
        given(readPort.countTerminals(FROM, TO, AS_OF)).willReturn(new TerminalQueryResult(5, 1, 4));

        var result = getAsOperations(FROM.toString(), TO.toString(), AS_OF.toString());

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var body = assertThat(result).bodyJson();
        body.extractingPath("$.dataBody").asMap().containsOnlyKeys("from", "to", "asOf", "receivedCount", "handoffRequestedCount",
            "handoffRate", "terminalCount", "resolvedCount", "closedCount", "unconfirmedAiClosureCandidateCount",
            "unconfirmedClosureCount", "automaticResolutionRate", "recontactRate")
            .containsEntry("automaticResolutionRate", null).containsEntry("unconfirmedClosureCount", null).containsEntry("recontactRate", null);
        body.extractingPath("$.dataBody.from").isEqualTo(FROM.toString());
        body.extractingPath("$.dataBody.to").isEqualTo(TO.toString());
        body.extractingPath("$.dataBody.asOf").isEqualTo(AS_OF.toString());
        body.extractingPath("$.dataBody.receivedCount").asNumber().isEqualTo(3);
        body.extractingPath("$.dataBody.handoffRequestedCount").asNumber().isEqualTo(2);
        body.extractingPath("$.dataBody.handoffRate").asNumber().isEqualTo(0.6667);
        body.extractingPath("$.dataBody.terminalCount").asNumber().isEqualTo(6);
        body.extractingPath("$.dataBody.resolvedCount").asNumber().isEqualTo(5);
        body.extractingPath("$.dataBody.closedCount").asNumber().isEqualTo(1);
        body.extractingPath("$.dataBody.unconfirmedAiClosureCandidateCount").asNumber().isEqualTo(4);
    }

    @Test
    void preservesAnIndependentCutoffAndReturnsNullRateWhenThereAreNoReceipts() {
        given(readPort.countReceipts(FROM, TO, FROM)).willReturn(new ReceiptQueryResult(0, 0));
        given(readPort.countTerminals(FROM, TO, FROM)).willReturn(new TerminalQueryResult(0, 0, 0));

        var result = getAsOperations(FROM.toString(), TO.toString(), FROM.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsEntry("handoffRate", null);
        assertThat(result).bodyJson().extractingPath("$.dataBody.handoffRequestedCount").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.terminalCount").asNumber().isEqualTo(0);
    }

    @Test
    void returnsNumericZeroForObservedReceiptsWithoutAnyHandoff() {
        given(readPort.countReceipts(FROM, TO, AS_OF)).willReturn(new ReceiptQueryResult(1, 0));
        given(readPort.countTerminals(FROM, TO, AS_OF)).willReturn(new TerminalQueryResult(0, 0, 0));

        var result = getAsOperations(FROM.toString(), TO.toString(), AS_OF.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.handoffRate").asNumber().isEqualTo(0.0);
    }

    @Test
    void preservesNanosecondBoundariesAgainstMicrosecondStorage() {
        Instant from = FROM.plusNanos(100);
        Instant to = TO.minusNanos(900);
        Instant asOf = AS_OF.plusNanos(100);
        given(readPort.countReceipts(FROM.plusNanos(1_000), TO, AS_OF.plusNanos(1_000))).willReturn(new ReceiptQueryResult(1, 0));
        given(readPort.countTerminals(FROM.plusNanos(1_000), TO, AS_OF.plusNanos(1_000))).willReturn(new TerminalQueryResult(0, 0, 0));

        var result = getAsOperations(from.toString(), to.toString(), asOf.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap()
            .containsEntry("from", from.toString()).containsEntry("to", to.toString()).containsEntry("asOf", asOf.toString());
        assertThat(result).bodyJson().extractingPath("$.dataBody.receivedCount").asNumber().isEqualTo(1);
    }

    @Test
    void acceptsAValidWindowWithNoRepresentableStorageTimestamp() {
        var result = getAsOperations(FROM.plusNanos(100).toString(), FROM.plusNanos(200).toString(), AS_OF.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap()
            .containsEntry("receivedCount", 0).containsEntry("terminalCount", 0).containsEntry("handoffRate", null);
        verifyNoInteractions(readPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-01T00:00:00Z", "2026-10-31T23:59:59Z", "2026-12-02T00:00:00.000001Z"})
    void rejectsEqualReversedAndOverLimitWindows(String to) {
        assertError(getAsOperations(FROM.toString(), to, AS_OF.toString()), HttpStatus.BAD_REQUEST, "SUPPORT_123");
        verifyNoInteractions(readPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0000-12-31T23:59:59Z", "+10000-01-01T00:00:00Z"})
    void rejectsUnsupportedTimestampRange(String asOf) {
        assertError(getAsOperations(FROM.toString(), TO.toString(), asOf), HttpStatus.BAD_REQUEST, "SUPPORT_123");
        verifyNoInteractions(readPort);
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL|2026-12-02T00:00:00Z|2026-12-03T00:00:00Z|SUPPORT_199|from",
        "broken|2026-12-02T00:00:00Z|2026-12-03T00:00:00Z|SUPPORT_198|from",
        "2026-11-01T00:00:00Z|NULL|2026-12-03T00:00:00Z|SUPPORT_199|to",
        "2026-11-01T00:00:00Z|2026-12-02|2026-12-03T00:00:00Z|SUPPORT_198|to",
        "2026-11-01T00:00:00Z|2026-12-02T00:00:00Z|NULL|SUPPORT_199|asOf",
        "2026-11-01T00:00:00Z|2026-12-02T00:00:00Z|bad-cutoff|SUPPORT_198|asOf"
    }, delimiter = '|', nullValues = "NULL")
    void reportsMissingAndMalformedTimestampsByField(String from, String to, String asOf, String code, String field) {
        var result = getAsOperations(from, to, asOf);

        assertError(result, HttpStatus.BAD_REQUEST, code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        verifyNoInteractions(readPort);
    }

    @Test
    void respondsUnavailableWhenTheReadFails() {
        given(readPort.countReceipts(FROM, TO, AS_OF)).willThrow(new DataAccessResourceFailureException("test failure detail"));

        var result = getAsOperations(FROM.toString(), TO.toString(), AS_OF.toString());

        assertError(result, HttpStatus.SERVICE_UNAVAILABLE, "SUPPORT_504");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultMessage")
            .isEqualTo("상담 지표를 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.");
    }

    @Test
    void rejectsAnAuthenticatedButUnlistedService() {
        var result = getAs(TestServiceTokens.bearer("order-service", SUPPORT), FROM.toString(), TO.toString(), AS_OF.toString());

        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(readPort);
    }

    @Test
    void requiresAServiceTokenForSupport() {
        assertUnauthorized(null);
        assertUnauthorized(TestServiceTokens.bearer(OPERATIONS, "order-service"));
        assertUnauthorized("Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue());
        verifyNoInteractions(readPort);
    }

    private void assertUnauthorized(String authorization) {
        var result = getAs(authorization, FROM.toString(), TO.toString(), AS_OF.toString());
        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
    }

    private static void assertError(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    private MvcTestResult getAsOperations(String from, String to, String asOf) {
        return getAs(TestServiceTokens.bearer(OPERATIONS, SUPPORT), from, to, asOf);
    }

    private MvcTestResult getAs(String authorization, String from, String to, String asOf) {
        var request = mvc.get().uri(PATH);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        if (from != null) {
            request.param("from", from);
        }
        if (to != null) {
            request.param("to", to);
        }
        if (asOf != null) {
            request.param("asOf", asOf);
        }
        return request.exchange();
    }
}
