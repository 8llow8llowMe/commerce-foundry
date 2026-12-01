package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ClaimRefundRecordingObservationInternalResponse;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.ManualRefundAlertObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundAlertObservationInfo;
import com.commercefoundry.domainlayer.order.application.port.in.ClaimRefundRecordingObservationInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.ManualRefundAlertObservationInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundAlertObservationProcessor;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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

/** 환불 기록 연속 실패 관측(#727)의 HTTP 계약 — operations-service 만 허용, 응답 모양 · no-store, 관측 불가 503. */
@WebMvcTest({ClaimRefundRecordingObservationInternalController.class, ManualRefundAlertObservationInternalController.class})
@Import({
    InternalResourceServerConfigurer.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class,
    ManualRefundAlertObservationInternalFacade.class,
    ManualRefundAlertObservationInternalPresenter.class
})
class ClaimRefundRecordingObservationInternalControllerTest {

    private static final String SELF = "order-service";
    private static final String PATH = "/internal/v1/claim-refund-recordings/observation";

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private ClaimRefundRecordingObservationInternalUseCase useCase;

    @MockitoBean
    private ManualRefundAlertObservationProcessor manualRefundObservation;

    private MvcTestResult getAs(String authorization) {
        var request = mvc.get().uri(PATH);
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }

    private MvcTestResult getAsOperations() {
        return getAs(TestServiceTokens.bearer("operations-service", SELF));
    }

    @Test
    @DisplayName("operations-service 토큰이면 200 · no-store 이고 기준 · 건수 · UTC 시각만 낸다")
    void operationsServiceIsAllowed() {
        given(useCase.observe()).willReturn(new ClaimRefundRecordingObservationInternalResponse(Instant.parse("2026-11-29T01:00:00.123456Z"), 3, 2,
            Instant.parse("2026-11-29T00:50:00Z")));

        MvcTestResult result = getAsOperations();

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.observedAt").isEqualTo("2026-11-29T01:00:00.123456Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.threshold").asNumber().isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.dataBody.stuckCount").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.oldestFirstFailedAt").isEqualTo("2026-11-29T00:50:00Z");
    }

    @Test
    @DisplayName("멈춘 클레임이 없으면 0 과 null 이다")
    void emptyIsZeroAndNull() {
        given(useCase.observe()).willReturn(new ClaimRefundRecordingObservationInternalResponse(Instant.parse("2026-11-29T01:00:00Z"), 3, 0, null));

        MvcTestResult result = getAsOperations();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.stuckCount").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.oldestFirstFailedAt").isNull();
    }

    @Test
    @DisplayName("관측 불가는 503 · ORDER_061 이고 0 건으로 보이지 않는다")
    void unavailableIs503() {
        given(useCase.observe()).willThrow(new OrderException(OrderErrorCode.CLAIM_REFUND_RECORDING_OBSERVATION_UNAVAILABLE));

        MvcTestResult result = getAsOperations();

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_061");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"payment-service", "delivery-service", "product-service"})
    @DisplayName("허용 목록 밖 서비스 토큰이면 403 · SECURITY_005 이고 유스케이스를 부르지 않는다")
    void otherServiceIsForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(getAs(TestServiceTokens.bearer(caller, SELF)).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("서비스 토큰이 없거나 사용자 토큰(ADMIN)이면 401 · SECURITY_007 이다")
    void withoutServiceTokenIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(getAs(null).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String admin = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(getAs(admin).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @Test
    void manualRefundAlertSourceReturnsOnlyTheWatermarkAndThreeBuckets() {
        var observedAt = Instant.parse("2026-11-29T01:00:00.123456Z");
        var oldestAt = Instant.parse("2026-11-29T00:50:00Z");
        var empty = new ManualRefundAlertObservationInfo.Bucket(0, null);
        given(manualRefundObservation.observe()).willReturn(new ManualRefundAlertObservationInfo(observedAt, 42,
            new ManualRefundAlertObservationInfo.Bucket(2, oldestAt), empty, empty));

        MvcTestResult result = getManualRefundAs(TestServiceTokens.bearer("operations-service", SELF));

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys(
            "observedAt", "scanGeneration", "permanentDivergence", "restorationFailed", "orderCleanupFailed");
        assertThat(result).bodyJson().extractingPath("$.dataBody.observedAt").isEqualTo("2026-11-29T01:00:00.123456Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.scanGeneration").asNumber().isEqualTo(42);
        assertThat(result).bodyJson().extractingPath("$.dataBody.permanentDivergence").asMap().containsOnlyKeys("count", "oldestAt");
        assertThat(result).bodyJson().extractingPath("$.dataBody.permanentDivergence.count").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.permanentDivergence.oldestAt").isEqualTo("2026-11-29T00:50:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.restorationFailed.count").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.restorationFailed.oldestAt").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderCleanupFailed.count").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.orderCleanupFailed.oldestAt").isNull();
    }

    @Test
    void manualRefundAlertSourceRejectsOtherServicesAndUserTokens() {
        String admin = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(getManualRefundAs(null).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(getManualRefundAs(admin).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        SecurityEnvelopeAssertions.assertEnvelope(
            getManualRefundAs(TestServiceTokens.bearer("payment-service", SELF)).getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(manualRefundObservation);
    }

    @Test
    void manualRefundAlertSourceMapsDatabaseFailureToSafeUnavailableResponse() throws Exception {
        given(manualRefundObservation.observe()).willThrow(new DataAccessResourceFailureException("sensitive cause"));

        MvcTestResult result = getManualRefundAs(TestServiceTokens.bearer("operations-service", SELF));

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_064");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("sensitive cause");
    }

    private MvcTestResult getManualRefundAs(String authorization) {
        var request = mvc.get().uri("/internal/v1/manual-refund-reconciliations/observation");
        if (authorization != null) {
            request.header(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request.exchange();
    }
}
