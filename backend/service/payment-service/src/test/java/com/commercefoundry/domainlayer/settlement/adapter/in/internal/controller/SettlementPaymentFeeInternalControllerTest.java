package com.commercefoundry.domainlayer.settlement.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse.Item;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementPaymentFeeInternalUseCase;
import com.commercefoundry.domainlayer.settlement.domain.model.SettlementPaymentFeeStatus;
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
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** 결제별 수수료 internal 조회 (#362) — 허용 호출자 · ids 벌크 검증 · 응답 칸(결제키 · 정산 금액 원문 없음). UseCase 는 가짜다(판정은 domain · Processor 시험). */
@WebMvcTest(SettlementPaymentFeeInternalController.class)
@Import({InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class})
class SettlementPaymentFeeInternalControllerTest {

    private static final String PATH = "/internal/v1/settlements/payment-fees";
    private static final String SELF = "payment-service";

    @Autowired MockMvcTester mvc;
    @MockitoBean SettlementPaymentFeeInternalUseCase useCase;

    @Test
    void operationsGetsFeesWithNoStoreAndOnlyContractFields() {
        given(useCase.getPaymentFees(List.of(2L, 1L, 3L))).willReturn(new SettlementPaymentFeeInternalResponse(true, List.of(
            new Item("2", SettlementPaymentFeeStatus.CONFIRMED.toMetadata(), MoneyItem.of(3_870, "KRW")),
            new Item("1", SettlementPaymentFeeStatus.PROVISIONAL.toMetadata(), MoneyItem.of(-500, "KRW")),
            new Item("3", SettlementPaymentFeeStatus.UNAVAILABLE.toMetadata(), null))));

        MvcTestResult result = get(service("operations-service"), "2,1,3");

        assertThat(result).hasStatusOk();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap().containsOnlyKeys("settlementEnabled", "items");
        assertThat(result).bodyJson().extractingPath("$.dataBody.settlementEnabled").isEqualTo(true);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0]").asMap().containsOnlyKeys("paymentId", "feeStatus", "feeAmount");
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].paymentId").isEqualTo("2");
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].feeStatus.code").isEqualTo("CONFIRMED");
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].feeAmount.amount").asNumber().isEqualTo(3_870);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[0].feeAmount.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[1].feeAmount.amount").asNumber().isEqualTo(-500);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[2].feeStatus.code").isEqualTo("UNAVAILABLE");
        assertThat(result).bodyJson().extractingPath("$.dataBody.items[2]").asMap().containsEntry("feeAmount", null);
        verify(useCase).getPaymentFees(List.of(2L, 1L, 3L));
    }

    @Test
    void disabledSettlementIsOkWithEmptyItems() {
        given(useCase.getPaymentFees(List.of(1L))).willReturn(new SettlementPaymentFeeInternalResponse(false, List.of()));

        MvcTestResult result = get(service("operations-service"), "1");

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.settlementEnabled").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataBody.items").asList().isEmpty();
    }

    @Test
    void duplicatesAreForwardedAsIsForTheFacadeToCollapse() {
        given(useCase.getPaymentFees(List.of(1L, 1L))).willReturn(new SettlementPaymentFeeInternalResponse(true, List.of()));

        assertThat(get(service("operations-service"), "1,1")).hasStatusOk();
        verify(useCase).getPaymentFees(List.of(1L, 1L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"order-service", "auth-service", "product-service", "delivery-service", "support-service"})
    void everyOtherServiceIsForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(get(service(caller), "1").getResponse(), SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @EnumSource(MemberRole.class)
    void userTokensAreUnauthorized(MemberRole role) {
        String token = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(get(token, "1").getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @Test
    void anonymousIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(get(null, "1").getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(useCase);
    }

    @Test
    void hundredIdsAreAcceptedButHundredAndOneAre400() {
        String hundred = LongStream.rangeClosed(1, 100).mapToObj(String::valueOf).collect(Collectors.joining(","));
        given(useCase.getPaymentFees(anyList())).willReturn(new SettlementPaymentFeeInternalResponse(true, List.of()));

        assertThat(get(service("operations-service"), hundred)).hasStatusOk();
        assertBadRequest(get(service("operations-service"), hundred + ",1"), "SETTLEMENT_119");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"''|SETTLEMENT_118", "0|SETTLEMENT_120", "1,-3|SETTLEMENT_120", "1,,2|SETTLEMENT_120", "a|PAYMENT_198"})
    void malformedIdsAre400(String ids, String code) {
        assertBadRequest(get(service("operations-service"), ids), code);
        verifyNoInteractions(useCase);
    }

    /** 인증된 요청에서는 메서드 검증이 {@code @PreAuthorize} 보다 먼저 돈다 — 허용되지 않은 서비스도 형식이 틀리면 400 이고 UseCase 에 닿지 않는다. */
    @Test
    void malformedIdsFromOtherServiceAre400BeforeAuthorization() {
        String hundredAndOne = LongStream.rangeClosed(1, 101).mapToObj(String::valueOf).collect(Collectors.joining(","));

        assertBadRequest(get(service("order-service"), hundredAndOne), "SETTLEMENT_119");
        verifyNoInteractions(useCase);
    }

    @Test
    void missingIdsParameterIs400() {
        assertBadRequest(mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, service("operations-service")).exchange(), "PAYMENT_199");
        verifyNoInteractions(useCase);
    }

    private void assertBadRequest(MvcTestResult result, String code) {
        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
    }

    private MvcTestResult get(String token, String ids) {
        var request = mvc.get().uri(PATH).param("ids", ids);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, token);
        }
        return request.exchange();
    }

    private static String service(String caller) {
        return TestServiceTokens.bearer(caller, SELF);
    }
}
