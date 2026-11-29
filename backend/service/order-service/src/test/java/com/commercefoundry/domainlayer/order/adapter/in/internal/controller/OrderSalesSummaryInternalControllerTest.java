package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderSalesSummaryInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.OrderSalesSummaryQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.service.OrderSalesSummaryInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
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
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 리포트용 주문 매출 집계(#220)의 HTTP 계약 — operations-service 만 허용, 응답 모양 · no-store, 기간 위반 400 {@code ORDER_058},
 * 누락 · 형식 400 {@code ORDER_199} · {@code ORDER_198}, 집계 불가 기록 500 {@code ORDER_060}. 실제 Facade · Processor · Presenter 에 저장소 포트만 목이다.
 */
@WebMvcTest(OrderSalesSummaryInternalController.class)
@Import({
    InternalResourceServerConfigurer.class,
    InternalTokenPropertiesConfig.class,
    JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class,
    OrderSalesSummaryInternalFacade.class,
    OrderSalesSummaryProcessor.class,
    OrderSalesSummaryInternalPresenter.class
})
class OrderSalesSummaryInternalControllerTest {

    private static final String SELF = "order-service";
    private static final String PATH = "/internal/v1/orders/sales-summary";
    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-02T00:00:00Z");

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private OrderSalesSummaryQueryPort queryPort;

    private MvcTestResult getAs(String authorization, String from, String to) {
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
        return request.exchange();
    }

    private MvcTestResult getAsOperations(String from, String to) {
        return getAs(TestServiceTokens.bearer("operations-service", SELF), from, to);
    }

    private static Money krw(long amount) {
        return Money.of(amount, CurrencyCode.KRW);
    }

    @Test
    @DisplayName("operations-service 토큰이면 정확히 31일도 200 · no-store 이고 집계 필드와 상품 아이디 문자열만 낸다")
    void operationsGetsAggregateFieldsOnly() {
        given(queryPort.findPaidOrderGroups(FROM, TO)).willReturn(List.of(
            new OrderSalesGroupQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, 2, krw(25_000), krw(6_000), krw(31_000))));
        given(queryPort.findRecordedRefunds(FROM, TO)).willReturn(List.of(
            new OrderSalesRefundQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, CurrencyCode.KRW, 7_000)));
        given(queryPort.findClaimOrderCounts(FROM, TO)).willReturn(List.of(
            new OrderSalesClaimCountQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, Claim.Type.CANCELLATION, 1),
            new OrderSalesClaimCountQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, Claim.Type.RETURN, 1)));
        given(queryPort.findProducts(eq(FROM), eq(TO), eq(CurrencyCode.KRW), anyInt())).willReturn(List.of(
            new OrderSalesProductQueryResult(7101L, "상품101", 3, krw(30_000), 2)));

        MvcTestResult result = getAsOperations(FROM.toString(), TO.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody").asMap()
            .containsOnlyKeys("from", "to", "definitionVersion", "groups", "products", "productsTruncated");
        assertThat(result).bodyJson().extractingPath("$.dataBody.from").isEqualTo("2026-11-01T00:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.to").isEqualTo("2026-12-02T00:00:00Z");
        assertThat(result).bodyJson().extractingPath("$.dataBody.definitionVersion").isEqualTo("v1");
        assertThat(result).bodyJson().extractingPath("$.dataBody.productsTruncated").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0]").asMap().containsOnlyKeys("shippingScope", "paidOrderCount", "itemsAmount",
            "shippingFeeAmount", "grossAmount", "refundedAmount", "netAmount", "cancellationOrderCount", "returnOrderCount");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].shippingScope").isEqualTo("DOMESTIC");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].paidOrderCount").asNumber().isEqualTo(2);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossAmount").asMap().containsOnlyKeys("amount", "currency");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossAmount.amount").asNumber().isEqualTo(31_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].grossAmount.currency").isEqualTo("KRW");
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].refundedAmount.amount").asNumber().isEqualTo(7_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].netAmount.amount").asNumber().isEqualTo(24_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].cancellationOrderCount").asNumber().isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups[0].returnOrderCount").asNumber().isEqualTo(1);
        assertThat(result).bodyJson().extractingPath("$.dataBody.products[0]").asMap()
            .containsOnlyKeys("productId", "productName", "quantity", "lineAmount", "orderCount");
        assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].productId").isEqualTo("7101");
        assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].productName").isEqualTo("상품101");
        assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].lineAmount.amount").asNumber().isEqualTo(30_000);
        assertThat(result).bodyJson().extractingPath("$.dataBody.products[0].orderCount").asNumber().isEqualTo(2);
    }

    @Test
    @DisplayName("대상 주문이 없으면 groups · products 는 빈 배열이다")
    void emptyResultIsArrays() {
        MvcTestResult result = getAsOperations(FROM.toString(), TO.toString());

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.dataBody.groups").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.dataBody.products").asArray().isEmpty();
        assertThat(result).bodyJson().extractingPath("$.dataBody.productsTruncated").isEqualTo(false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-01T00:00:00Z", "2026-10-31T23:59:59Z", "2026-12-02T00:00:00.000001Z"})
    @DisplayName("같은 시각 · 역순 · 31일 초과는 400 ORDER_058 이고 조회하지 않는다")
    void invalidPeriodIs400(String to) {
        MvcTestResult result = getAsOperations(FROM.toString(), to);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_058");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
        verifyNoInteractions(queryPort);
    }

    @ParameterizedTest
    @CsvSource(value = {
        "NULL|2026-12-02T00:00:00Z|ORDER_199|from",
        "broken|2026-12-02T00:00:00Z|ORDER_198|from",
        "2026-11-01T00:00:00Z|NULL|ORDER_199|to",
        "2026-11-01T00:00:00Z|2026-12-02|ORDER_198|to"
    }, delimiter = '|', nullValues = "NULL")
    @DisplayName("시각 누락은 400 ORDER_199, 형식 오류는 400 ORDER_198 이고 조회하지 않는다")
    void missingAndMalformedParameters(String from, String to, String code, String field) {
        MvcTestResult result = getAsOperations(from, to);

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.fieldErrors[0].field").isEqualTo(field);
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("집계할 수 없는 기록(합계 overflow)은 부분 그룹 없이 500 ORDER_060 이다")
    void inconsistentIs500WithoutPartialBody() {
        given(queryPort.findPaidOrderGroups(FROM, TO)).willThrow(new OrderException(OrderErrorCode.SALES_SUMMARY_INCONSISTENT));

        MvcTestResult result = getAsOperations(FROM.toString(), TO.toString());

        assertThat(result).hasStatus(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(result).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_060");
        assertThat(result).bodyJson().extractingPath("$.dataBody").isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"payment-service", "delivery-service", "product-service", "auth-service"})
    @DisplayName("허용 목록 밖 서비스 토큰이면 403 · SECURITY_005 이고 조회하지 않는다")
    void otherServiceIsForbidden(String caller) {
        SecurityEnvelopeAssertions.assertEnvelope(getAs(TestServiceTokens.bearer(caller, SELF), FROM.toString(), TO.toString()).getResponse(),
            SecurityErrorCode.FORBIDDEN);
        verifyNoInteractions(queryPort);
    }

    @Test
    @DisplayName("서비스 토큰이 없거나 사용자 토큰(ADMIN)이면 401 · SECURITY_007 이다")
    void withoutServiceTokenIsUnauthorized() {
        SecurityEnvelopeAssertions.assertEnvelope(getAs(null, FROM.toString(), TO.toString()).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String admin = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.ADMIN).tokenValue();
        SecurityEnvelopeAssertions.assertEnvelope(getAs(admin, FROM.toString(), TO.toString()).getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        verifyNoInteractions(queryPort);
    }
}
