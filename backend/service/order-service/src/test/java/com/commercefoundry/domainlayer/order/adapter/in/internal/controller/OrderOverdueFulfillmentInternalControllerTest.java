package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderOverdueFulfillmentInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.port.out.OrderOverdueFulfillmentQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderOverdueFulfillmentQueryPort.CandidateQueryResult;
import com.commercefoundry.domainlayer.order.application.service.OrderOverdueFulfillmentInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderOverdueFulfillmentProcessor;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.TransactionSystemException;

@WebMvcTest(OrderOverdueFulfillmentInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, OrderOverdueFulfillmentInternalFacade.class, OrderOverdueFulfillmentProcessor.class,
    OrderOverdueFulfillmentInternalPresenter.class, OrderOverdueFulfillmentInternalControllerTest.FixedClock.class})
class OrderOverdueFulfillmentInternalControllerTest {

    private static final String PATH = "/internal/v1/orders/overdue-fulfillment-candidates";
    private static final String SELF = "order-service";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-02T00:00:00.000001Z");
    private static final long ORDER_ID = 9_007_199_254_740_993L;

    @Autowired private MockMvcTester mvc;
    @MockitoBean private OrderOverdueFulfillmentQueryPort queryPort;

    @Test
    void exposesOnlyCandidateFactsAndPreservesTruncationAndMissingEvidence() {
        given(queryPort.findCandidates(any(), eq(2))).willReturn(List.of(
            new CandidateQueryResult(ORDER_ID, FROM), new CandidateQueryResult(ORDER_ID + 1, FROM)));
        given(queryPort.existsWithoutApprovalEvidence()).willReturn(true);

        var result = validRequest("1").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of(
            "candidates", List.of(Map.of("orderId", Long.toString(ORDER_ID), "approvedAt", FROM.toString())),
            "truncated", true,
            "missingApprovalEvidence", true
        ));
        verify(queryPort).findCandidates(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 1), 2);
    }

    @Test
    void returnsAnExplicitEmptySuccessAtTheMaximumLimit() {
        var result = validRequest("50").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of(
            "candidates", List.of(), "truncated", false, "missingApprovalEvidence", false
        ));
        verify(queryPort).findCandidates(new OrderOverdueFulfillmentQuery(FROM, CUTOFF, 50), 51);
    }

    @Test
    void onlyOperationsServiceForTheOrderAudienceMayRead() {
        SecurityEnvelopeAssertions.assertEnvelope(validRequest("1").exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("operations-service", "delivery-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String userJwt = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        assertDenied("Bearer " + userJwt, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("delivery-service", SELF), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({
        "not-an-instant, 2026-12-01T00:00:00Z, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, NaN, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-11-01T00:00:00Z, 1, ORDER_069",
        "2026-11-01T00:00:00Z, 2026-12-02T00:00:00.000001Z, 1, ORDER_069",
        "2026-11-01T00:00:00.000000001Z, 2026-12-01T00:00:00Z, 1, ORDER_069",
        "1969-12-31T23:59:59Z, 1970-01-01T00:00:00Z, 1, ORDER_069",
        "2026-11-02T00:00:00Z, 2026-12-02T00:00:00.000002Z, 1, ORDER_069",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 0, ORDER_069",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 51, ORDER_069"
    })
    void rejectsInvalidInputsBeforeReading(String from, String cutoff, String limit, String code) {
        var result = mvc.get().uri(PATH).param("fromInclusive", from).param("cutoffExclusive", cutoff).param("limit", limit)
            .header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertBadRequest(result, code);
        verifyNoInteractions(queryPort);
    }

    @Test
    void requiresAllThreeQueryParameters() {
        var result = mvc.get().uri(PATH).param("fromInclusive", FROM.toString()).param("cutoffExclusive", CUTOFF.toString())
            .header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertBadRequest(result, "ORDER_199");
        verifyNoInteractions(queryPort);
    }

    @Test
    void treatsFailureInEitherReadOrTheTransactionAsUnavailable() throws Exception {
        given(queryPort.findCandidates(any(), eq(2)))
            .willReturn(List.of(new CandidateQueryResult(ORDER_ID, FROM)))
            .willThrow(new QueryTimeoutException("synthetic query timeout"), new TransactionSystemException("synthetic transaction failure"));
        given(queryPort.existsWithoutApprovalEvidence()).willThrow(new QueryTimeoutException("synthetic evidence timeout"));

        for (int attempt = 0; attempt < 3; attempt++) {
            var result = validRequest("1").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();
            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_070");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic", Long.toString(ORDER_ID));
        }
    }

    private static void assertBadRequest(MvcTestResult result, String code) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private void assertDenied(String token, SecurityErrorCode code) {
        SecurityEnvelopeAssertions.assertEnvelope(validRequest("1").header(HttpHeaders.AUTHORIZATION, token).exchange().getResponse(), code);
    }

    private MockMvcTester.MockMvcRequestBuilder validRequest(String limit) {
        return mvc.get().uri(PATH).param("fromInclusive", FROM.toString()).param("cutoffExclusive", CUTOFF.toString()).param("limit", limit);
    }

    private static String operationsToken() {
        return TestServiceTokens.bearer("operations-service", SELF);
    }

    @TestConfiguration
    static class FixedClock {
        @Bean
        Clock clock() {
            return Clock.fixed(CUTOFF, ZoneOffset.UTC);
        }
    }
}
