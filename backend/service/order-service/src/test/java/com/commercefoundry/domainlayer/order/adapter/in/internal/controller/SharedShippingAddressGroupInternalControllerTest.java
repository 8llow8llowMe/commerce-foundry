package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.SharedShippingAddressGroupInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.port.out.SharedShippingAddressGroupQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.SharedShippingAddressGroupQueryPort.GroupQueryResult;
import com.commercefoundry.domainlayer.order.application.service.SharedShippingAddressGroupInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.SharedShippingAddressGroupProcessor;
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
 * 같은 배송지 묶음 internal 조회(#224)의 HTTP 계약 — operations-service 만 허용, 대표 주문 아이디(문자열) · 회원 수 · 마지막 주문 시각만 싣고 no-store,
 * 바인딩 오류 400 ORDER_198 · ORDER_199, 입력 오류 400 ORDER_086, 조회 불가 503 ORDER_087.
 */
@WebMvcTest(SharedShippingAddressGroupInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, SharedShippingAddressGroupInternalFacade.class, SharedShippingAddressGroupProcessor.class,
    SharedShippingAddressGroupInternalPresenter.class, SharedShippingAddressGroupInternalControllerTest.FixedClock.class})
class SharedShippingAddressGroupInternalControllerTest {

    private static final String PATH = "/internal/v1/orders/shared-shipping-address-groups";
    private static final String SELF = "order-service";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00.000001Z");
    private static final Instant CUTOFF = Instant.parse("2026-12-02T00:00:00.000001Z");
    private static final Instant LAST_AT = Instant.parse("2026-11-20T09:30:00.000002Z");
    private static final long ORDER_ID = 9_007_199_254_740_993L;

    @Autowired private MockMvcTester mvc;
    @MockitoBean private SharedShippingAddressGroupQueryPort queryPort;

    @Test
    void exposesOnlyRepresentativeOrderCountAndLastOrderedAtAndPreservesTruncation() throws Exception {
        given(queryPort.findGroups(any(), eq(3))).willReturn(List.of(
            new GroupQueryResult(ORDER_ID, 3, LAST_AT),
            new GroupQueryResult(ORDER_ID + 2, 5, FROM),
            new GroupQueryResult(ORDER_ID + 4, 7, LAST_AT)));

        var result = validRequest("2").param("minMembers", "3").param("afterOrderId", "7").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of(
            "groups", List.of(
                Map.of("representativeOrderId", Long.toString(ORDER_ID), "memberCount", 3, "lastOrderedAt", LAST_AT.toString()),
                Map.of("representativeOrderId", Long.toString(ORDER_ID + 2), "memberCount", 5, "lastOrderedAt", FROM.toString())),
            "truncated", true
        ));
        assertThat(result.getResponse().getContentAsString()).doesNotContainIgnoringCase("memberId", "address", "postal", "recipient", "phone", "amount");
        verify(queryPort).findGroups(new SharedShippingAddressGroupQuery(FROM, CUTOFF, 3, 7, 2), 3);
    }

    @Test
    void defaultsTheCursorToZeroAndReturnsAnExplicitEmptySuccessAtTheMaximumLimit() {
        var result = validRequest("500").param("minMembers", "100").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isEqualTo(Map.of("groups", List.of(), "truncated", false));
        verify(queryPort).findGroups(new SharedShippingAddressGroupQuery(FROM, CUTOFF, 100, 0, 500), 501);
    }

    @Test
    void onlyOperationsServiceForTheOrderAudienceMayRead() {
        SecurityEnvelopeAssertions.assertEnvelope(validRequest("1").param("minMembers", "3").exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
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
        "not-an-instant, 2026-12-01T00:00:00Z, 3, 0, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, two, 0, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 3, x, 1, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 3, 0, NaN, ORDER_198",
        "2026-11-01T00:00:00Z, 2026-11-01T00:00:00Z, 3, 0, 1, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-02T00:00:00.000001Z, 3, 0, 1, ORDER_086",
        "2026-11-01T00:00:00.000000001Z, 2026-12-01T00:00:00Z, 3, 0, 1, ORDER_086",
        "1969-12-31T23:59:59Z, 1970-01-01T00:00:00Z, 3, 0, 1, ORDER_086",
        "2026-11-02T00:00:00Z, 2026-12-02T00:00:00.000002Z, 3, 0, 1, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 2, 0, 1, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 101, 0, 1, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 3, -1, 1, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 3, 0, 0, ORDER_086",
        "2026-11-01T00:00:00Z, 2026-12-01T00:00:00Z, 3, 0, 501, ORDER_086"
    })
    void rejectsInvalidInputsBeforeReading(String from, String cutoff, String minMembers, String after, String limit, String code) throws Exception {
        var result = mvc.get().uri(PATH).param("fromInclusive", from).param("cutoffExclusive", cutoff).param("minMembers", minMembers)
            .param("afterOrderId", after).param("limit", limit).header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertBadRequest(result, code);
        assertThat(result.getResponse().getContentAsString()).as("입력값을 되돌려 싣지 않는다").doesNotContain("not-an-instant", "NaN", "two");
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource({"fromInclusive, yesterday", "cutoffExclusive, now", "minMembers, 2.5", "afterOrderId, 9223372036854775808", "limit, ten"})
    void namesTheMalformedParameterInFieldErrors(String parameter, String value) {
        var params = new LinkedHashMap<String, String>();
        params.put("fromInclusive", FROM.toString());
        params.put("cutoffExclusive", CUTOFF.toString());
        params.put("minMembers", "3");
        params.put("afterOrderId", "0");
        params.put("limit", "1");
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
    @ValueSource(strings = {"fromInclusive", "cutoffExclusive", "minMembers", "limit"})
    void requiresEveryArgumentExceptTheCursor(String missing) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("fromInclusive", FROM.toString());
        params.put("cutoffExclusive", CUTOFF.toString());
        params.put("minMembers", "3");
        params.put("limit", "1");
        params.remove(missing);
        var request = mvc.get().uri(PATH);
        params.forEach(request::param);

        var result = request.header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();

        assertBadRequest(result, "ORDER_199");
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(missing);
        verifyNoInteractions(queryPort);
    }

    @Test
    void treatsReadOrTransactionFailureAsUnavailableWithoutLeakingCause() throws Exception {
        given(queryPort.findGroups(any(), eq(2)))
            .willThrow(new QueryTimeoutException("synthetic query timeout"), new TransactionSystemException("synthetic transaction failure"));

        for (int attempt = 0; attempt < 2; attempt++) {
            var result = validRequest("1").param("minMembers", "3").header(HttpHeaders.AUTHORIZATION, operationsToken()).exchange();
            assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_087");
            assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("synthetic");
        }
    }

    private static void assertBadRequest(MvcTestResult result, String code) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private void assertDenied(String token, SecurityErrorCode code) {
        var result = validRequest("1").param("minMembers", "3").header(HttpHeaders.AUTHORIZATION, token).exchange();
        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), code);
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
