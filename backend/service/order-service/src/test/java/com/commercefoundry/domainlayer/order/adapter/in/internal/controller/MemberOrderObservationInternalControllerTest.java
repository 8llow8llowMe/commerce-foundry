package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.MemberOrderObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.ClaimStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.OrderStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.RefundFailure;
import com.commercefoundry.domainlayer.order.application.service.MemberOrderObservationInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.MemberOrderObservationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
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
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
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
import org.springframework.transaction.CannotCreateTransactionException;

/** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2)의 HTTP 계약 — auth-service 만 허용, 응답 모양 · no-store, memberId 검증, 관측 불가 503 ORDER_071. */
@WebMvcTest(MemberOrderObservationInternalController.class)
@Import({
    InternalResourceServerConfigurer.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class,
    MemberOrderObservationInternalFacade.class,
    MemberOrderObservationInternalPresenter.class
})
class MemberOrderObservationInternalControllerTest {

    private static final String SELF = "order-service";
    private static final String CALLER = "auth-service";
    private static final String PATH = "/internal/v1/members/%s/order-observation";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private MemberOrderObservationProcessor processor;

    private MvcTestResult getAs(String memberId, String authorization) {
        var request = mvc.get().uri(PATH.formatted(memberId));
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private MvcTestResult getAsAuth(String memberId) {
        return getAs(memberId, TestServiceTokens.bearer(CALLER, SELF));
    }

    @Test
    @DisplayName("auth-service 토큰이면 200 · no-store 이고 관측 시각 · 주문 상태 전부 · 클레임 조합만 낸다")
    void authServiceIsAllowed() {
        List<OrderStatusCount> orders = Arrays.stream(OrderStatus.values())
            .map(status -> new OrderStatusCount(status, status == OrderStatus.DELIVERED ? 2 : 0)).toList();
        given(processor.observe(42L)).willReturn(new MemberOrderObservationInfo(Instant.parse("2026-12-15T01:00:00.123456Z"), orders, List.of(
            new ClaimStatusCount(Claim.Type.RETURN, Claim.Status.REQUESTED, null, 1),
            new ClaimStatusCount(Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, RefundFailure.UNCONFIRMED, 3))));

        MvcTestResult result = getAsAuth("42");

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("observedAt", "orderStatusCounts", "claimStatusCounts");
        assertThat(result).bodyJson().extractingPath("$.dataBody.observedAt").isEqualTo("2026-12-15T01:00:00.123456Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts").asArray().hasSize(OrderStatus.values().length);
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts[0]").asMap().containsOnlyKeys("status", "count");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts[0].status").isEqualTo("PENDING_PAYMENT");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts[0].count").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts[6].status").isEqualTo("DELIVERED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderStatusCounts[6].count").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts").asArray().hasSize(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[0]").asMap()
            .containsOnlyKeys("type", "status", "refundFailure", "count");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[0].type").isEqualTo("RETURN");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[0].refundFailure").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[1].type").isEqualTo("CANCELLATION");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[1].status").isEqualTo("REFUND_FAILED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[1].refundFailure").isEqualTo("UNCONFIRMED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.claimStatusCounts[1].count").asNumber().isEqualTo(3);
    }

    @Test
    @DisplayName("DB 조회 실패는 503 · ORDER_071 이고 원인 메시지를 내지 않는다")
    void databaseFailureIs503() throws Exception {
        given(processor.observe(anyLong())).willThrow(new DataAccessResourceFailureException("sensitive cause"));

        MvcTestResult result = getAsAuth("42");

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_071");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("sensitive cause");
    }

    @Test
    @DisplayName("트랜잭션 시작 실패도 503 · ORDER_071 이다")
    void transactionFailureIs503() {
        given(processor.observe(anyLong())).willThrow(new CannotCreateTransactionException("sensitive tx"));

        MvcTestResult result = getAsAuth("42");

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_071");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "0 | ORDER_142",
        "-1 | ORDER_142",
        "abc | ORDER_198",
        "9223372036854775808 | ORDER_198"
    })
    @DisplayName("memberId 가 양수가 아니면 400 · ORDER_142, 숫자가 아니면 ORDER_198 이고 조회하지 않는다")
    void validatesMemberId(String memberId, String code) {
        MvcTestResult result = getAsAuth(memberId);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo("memberId");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(processor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"payment-service", "support-service", "operations-service", "delivery-service"})
    @DisplayName("허용 목록 밖 서비스 토큰이면 403 · SECURITY_005 이고 조회하지 않는다")
    void otherServiceIsForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(getAs("42", TestServiceTokens.bearer(caller, SELF)).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(processor);
    }

    @Test
    @DisplayName("서비스 토큰이 없거나 사용자 토큰(CUSTOMER · ADMIN)이거나 대상 서비스가 다르면 401 · SECURITY_007 이다")
    void withoutServiceTokenIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(getAs("42", null).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        for (MemberRole role : List.of(MemberRole.CUSTOMER, MemberRole.ADMIN)) {
            String user = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(42L, role).tokenValue();
            SecurityEnvelopeAssertions.assertEnvelope(getAs("42", user).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        }
        SecurityEnvelopeAssertions.assertEnvelope(getAs("42", TestServiceTokens.bearer(CALLER, "payment-service")).getResponse(),
            SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(processor);
    }
}
