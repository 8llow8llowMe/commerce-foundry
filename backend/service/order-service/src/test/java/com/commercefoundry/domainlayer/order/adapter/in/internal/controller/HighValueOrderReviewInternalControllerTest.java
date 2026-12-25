package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.HighValueOrderReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.port.out.HighValueOrderReviewQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.HighValueOrderReviewQueryPort.CandidateQueryResult;
import com.commercefoundry.domainlayer.order.application.service.HighValueOrderReviewInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.HighValueOrderReviewProcessor;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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

/**
 * 고액 주문 검토 후보 internal 조회(#224)의 HTTP 계약 — operations-service 만 허용, 주문 아이디(문자열) · 주문 생성 시각만 싣고 no-store,
 * 바인딩 오류 400 ORDER_198 · ORDER_199, 입력 오류 400 ORDER_084, 조회 불가 503 ORDER_085.
 */
@WebMvcTest(HighValueOrderReviewInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, HighValueOrderReviewInternalFacade.class, HighValueOrderReviewProcessor.class,
    HighValueOrderReviewInternalPresenter.class, HighValueOrderReviewInternalControllerTest.FixedClock.class})
class HighValueOrderReviewInternalControllerTest {

    private static final String PATH = "/internal/v1/orders/high-value-review-candidates";
    private static final String SELF = "order-service";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-02T00:00:00.000001Z");
    private static final Instant LAST_AT = Instant.parse("2026-11-20T09:30:00.000002Z");
    private static final long ORDER_ID = 9_007_199_254_740_993L;

    @Autowired private MockMvcTester mvc;
    @MockitoBean private HighValueOrderReviewQueryPort queryPort;

    @Test
    void exposesOnlyOrderIdAndOrderedAtAndPreservesTruncation() throws Exception {
        given(queryPort.findCandidates(any(), eq(3))).willReturn(List.of(
            new CandidateQueryResult(ORDER_ID, LAST_AT), new CandidateQueryResult(ORDER_ID + 2, FROM), new CandidateQueryResult(ORDER_ID + 4, LAST_AT)));

        var result = validRequest("2").param("afterOrderId", "7").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of(
            "candidates", List.of(
                Map.of("orderId", Long.toString(ORDER_ID), "orderedAt", LAST_AT.toString()),
                Map.of("orderId", Long.toString(ORDER_ID + 2), "orderedAt", FROM.toString())),
            "truncated", true
        ));
        assertThat(result.getResponse().getContentAsString()).doesNotContainIgnoringCase("memberId", "amount", "currency");
        verify(queryPort).findCandidates(new HighValueOrderReviewQuery(FROM, CUTOFF, 1_000_000, 100_000, 7, 2), 3);
    }

    @Test
    void defaultsTheCursorToZeroAndReturnsAnExplicitEmptySuccessAtTheMaximumLimit() {
        var result = validRequest("50").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("candidates", List.of(), "truncated", false));
        verify(queryPort).findCandidates(new HighValueOrderReviewQuery(FROM, CUTOFF, 1_000_000, 100_000, 0, 50), 51);
    }

    @Test
    void onlyOperationsServiceForTheOrderAudienceMayRead() {
        SecurityEnvelopeAssertions.assertEnvelope(validRequest("1").exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("operations-service", "delivery-service"), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String userJwt = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        assertDenied("Bearer " + userJwt, SecurityErrorCode.SERVICE_UNAUTHORIZED);
        assertDenied(TestServiceTokens.bearer("auth-service", SELF), SecurityErrorCode.FORBIDDEN);
        assertDenied(TestServiceTokens.bearer("delivery-service", SELF), SecurityErrorCode.FORBIDDEN);
        assertDenied(TestServiceTokens.bearer("payment-service", SELF), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({
        "not-an-instant, 2026-12-01T00:00:00Z, 1, 1, 0, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, won, 1, 0, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 10.5, 0, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 1, x, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 1, 0, NaN, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-11-01T00:00:00Z, 1, 1, 0, 1, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-02T00:00:00.000001Z, 1, 1, 0, 1, ORDER_084",
        "2026-11-01T00:00:00.000000001Z, 2026-12-01T00:00:00Z, 1, 1, 0, 1, ORDER_084",
        "1969-12-31T23:59:59Z, 1970-01-01T00:00:00Z, 1, 1, 0, 1, ORDER_084",
        "2026-11-02T00:00:00Z, 2026-12-02T00:00:00.000002Z, 1, 1, 0, 1, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 0, 1, 0, 1, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 0, 0, 1, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 1, -1, 1, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 1, 0, 0, ORDER_084",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 1, 1, 0, 51, ORDER_084"
    })
    void rejectsInvalidInputsBeforeReading(String from, String cutoff, String minKrw, String minUsd, String after, String limit, String code) throws Exception {
        var result = mvc.get().uri(PATH).param("fromInclusive", from).param("cutoffExclusive", cutoff)
            .param("minKrwAmount", minKrw).param("minUsdAmount", minUsd).param("afterOrderId", after).param("limit", limit)
            .header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertBadRequest(result, code);
        assertThat(result.getResponse().getContentAsString()).as("입력값을 되돌려 싣지 않는다").doesNotContain("not-an-instant", "NaN", "won", "10.5");
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({"fromInclusive, yesterday", "cutoffExclusive, now", "minKrwAmount, 9223372036854775808", "minUsdAmount, 2.5",
        "afterOrderId, 9223372036854775808", "limit, ten"})
    void namesTheMalformedParameterInFieldErrors(String parameter, String value) {
        var params = validParams();
        params.put("afterOrderId", "0");
        params.put(parameter, value);
        var request = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, operationsToken());
        params.forEach(request::param);

        var result = request.exchange();

        assertBadRequest(result, "ORDER_198");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(parameter);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].code").isEqualTo("ORDER_198");
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"fromInclusive", "cutoffExclusive", "minKrwAmount", "minUsdAmount", "limit"})
    void requiresEveryArgumentExceptTheCursor(String missing) {
        var params = validParams();
        params.remove(missing);
        var request = mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, operationsToken());
        params.forEach(request::param);

        var result = request.exchange();

        assertBadRequest(result, "ORDER_199");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(missing);
        verifyNoInteractions(queryPort);
    }

    @Test
    void treatsReadOrTransactionFailureAsUnavailableWithoutLeakingCause() throws Exception {
        given(queryPort.findCandidates(any(), eq(2)))
            .willThrow(new QueryTimeoutException("synthetic query timeout"), new TransactionSystemException("synthetic transaction failure"));

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = validRequest("1").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();
            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_085");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic");
        }
    }

    private static void assertBadRequest(MvcTestResult result, String code) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private void assertDenied(String token, SecurityErrorCode code) {
        var result = validRequest("1").header(HttpHeaders.AUTHORIZATION, token).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), code);
    }

    private MockMvcTester.MockMvcRequestBuilder validRequest(String limit) {
        var params = validParams();
        params.put("limit", limit);
        var request = mvc.get().uri(PATH);
        params.forEach(request::param);
        return request;
    }

    private static Map<String, String> validParams() {
        var params = new LinkedHashMap<String, String>();
        params.put("fromInclusive", FROM.toString());
        params.put("cutoffExclusive", CUTOFF.toString());
        params.put("minKrwAmount", "1000000");
        params.put("minUsdAmount", "100000");
        params.put("limit", "1");
        return params;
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
