package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.UnresolvedReturnReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.port.out.UnresolvedReturnReviewQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.UnresolvedReturnReviewQueryPort.CandidateQueryResult;
import com.commercefoundry.domainlayer.order.application.service.UnresolvedReturnReviewInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.UnresolvedReturnReviewProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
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
import java.util.HashMap;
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

/** 미처리 반품 검토 후보 internal 조회(#224)의 HTTP 계약 — operations-service 만 허용, 응답 모양 · no-store, 입력 400 ORDER_072, 조회 불가 503 ORDER_073. */
@WebMvcTest(UnresolvedReturnReviewInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, UnresolvedReturnReviewInternalFacade.class, UnresolvedReturnReviewProcessor.class,
    UnresolvedReturnReviewInternalPresenter.class, UnresolvedReturnReviewInternalControllerTest.FixedClock.class})
class UnresolvedReturnReviewInternalControllerTest {

    private static final String PATH = "/internal/v1/claims/unresolved-return-review-candidates";
    private static final String SELF = "order-service";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-02T00:00:00.000001Z");
    private static final Instant APPROVED_AT = Instant.parse("2026-11-03T00:00:00.000002Z");
    private static final Instant NEXT_AT = Instant.parse("2026-11-03T00:05:00.000003Z");
    private static final long CLAIM_ID = 9_007_199_254_740_993L;
    private static final long ORDER_ID = 9_007_199_254_740_995L;

    @Autowired private MockMvcTester mvc;
    @MockitoBean private UnresolvedReturnReviewQueryPort queryPort;

    @Test
    void exposesCandidateFactsAsStringIdsAndPreservesTruncation() {
        given(queryPort.findCandidates(any(), eq(3))).willReturn(List.of(
            new CandidateQueryResult(CLAIM_ID, ORDER_ID, Claim.Status.APPROVED, FROM, APPROVED_AT, 2, NEXT_AT),
            new CandidateQueryResult(CLAIM_ID + 2, ORDER_ID + 2, Claim.Status.REQUESTED, FROM, null, 0, null),
            new CandidateQueryResult(CLAIM_ID + 4, ORDER_ID + 4, Claim.Status.REFUND_FAILED, FROM, APPROVED_AT, 5, NEXT_AT)));

        var result = validRequest("2").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var requested = new HashMap<String, Object>();
        requested.put("claimId", Long.toString(CLAIM_ID + 2));
        requested.put("orderId", Long.toString(ORDER_ID + 2));
        requested.put("status", "REQUESTED");
        requested.put("requestedAt", FROM.toString());
        requested.put("approvedAt", null);
        requested.put("attemptCount", 0);
        requested.put("nextAttemptAt", null);
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of(
            "candidates", List.of(
                Map.of("claimId", Long.toString(CLAIM_ID), "orderId", Long.toString(ORDER_ID), "status", "APPROVED",
                    "requestedAt", FROM.toString(), "approvedAt", APPROVED_AT.toString(), "attemptCount", 2, "nextAttemptAt", NEXT_AT.toString()),
                requested),
            "truncated", true
        ));
        verify(queryPort).findCandidates(new UnresolvedReturnReviewQuery(FROM, CUTOFF, 2), 3);
    }

    @Test
    void returnsAnExplicitEmptySuccessAtTheMaximumLimit() {
        var result = validRequest("50").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("candidates", List.of(), "truncated", false));
        verify(queryPort).findCandidates(new UnresolvedReturnReviewQuery(FROM, CUTOFF, 50), 51);
    }

    @Test
    void onlyOperationsServiceForTheOrderAudienceMayRead() {
        SecurityEnvelopeAssertions.assertEnvelope(validRequest("1").exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("operations-service", "delivery-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String userJwt = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        assertDenied("Bearer " + userJwt, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("delivery-service", SELF), SecurityErrorCode.FORBIDDEN);
        assertDenied(TestServiceTokens.bearer("payment-service", SELF), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({
        "not-an-instant, 2026-12-01T00:00:00Z, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, NaN, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-11-01T00:00:00Z, 1, ORDER_072",
        "2026-11-01T00:00:00Z, 2026-12-02T00:00:00.000001Z, 1, ORDER_072",
        "2026-11-01T00:00:00.000000001Z, 2026-12-01T00:00:00Z, 1, ORDER_072",
        "1969-12-31T23:59:59Z, 1970-01-01T00:00:00Z, 1, ORDER_072",
        "2026-11-02T00:00:00Z, 2026-12-02T00:00:00.000002Z, 1, ORDER_072",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 0, ORDER_072",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 51, ORDER_072"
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
    void treatsReadOrTransactionFailureAsUnavailableWithoutLeakingCause() throws Exception {
        given(queryPort.findCandidates(any(), eq(2)))
            .willThrow(new QueryTimeoutException("synthetic query timeout"), new TransactionSystemException("synthetic transaction failure"));

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = validRequest("1").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();
            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_073");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic");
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
