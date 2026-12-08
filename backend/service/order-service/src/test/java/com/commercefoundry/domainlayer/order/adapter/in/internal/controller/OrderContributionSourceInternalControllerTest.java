package com.commercefoundry.domainlayer.order.adapter.in.internal.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderContributionSourceInternalPresenter;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Approval;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Line;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.OrderAmounts;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.Refund;
import com.commercefoundry.domainlayer.order.application.port.out.OrderContributionSourceQueryPort.RefundLine;
import com.commercefoundry.domainlayer.order.application.service.OrderContributionSourceInternalFacade;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderContributionSourceProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.internal.InternalTokenPropertiesConfig;
import com.commercefoundry.security.resourceserver.InternalResourceServerConfigurer;
import com.commercefoundry.security.resourceserver.ResourceServerSecurityConfigurer;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.token.JwtVerificationPropertiesConfig;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@WebMvcTest(OrderContributionSourceInternalController.class)
@Import({
    InternalResourceServerConfigurer.class, InternalTokenPropertiesConfig.class, JwtVerificationPropertiesConfig.class,
    ResourceServerSecurityConfigurer.class, OrderContributionSourceInternalFacade.class, OrderContributionSourceProcessor.class,
    OrderContributionSourceInternalPresenter.class
})
class OrderContributionSourceInternalControllerTest {

    private static final String PATH = "/internal/v1/orders/sales-lines";
    private static final String SELF = "order-service";
    private static final String OPERATIONS = TestServiceTokens.bearer("operations-service", SELF);
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final String TO = "2026-12-02T00:00:00Z";
    private static final long ORDER_ID = 9_007_199_254_740_993L;
    private static final CurrencyCode KRW = CurrencyCode.KRW;

    @Autowired
    private MockMvcTester mvc;
    @MockitoBean
    private OrderContributionSourceQueryPort queryPort;
    @MockitoBean
    private Clock clock;

    @Test
    void returnsOnlyOriginalFactsWithStringIdsAndExplicitRestockEvidence() {
        given(queryPort.findApprovals(any(), eq(2))).willReturn(List.of(
            new Approval(21L, ORDER_ID, ORDER_ID, 31L, FROM, 1_100L, KRW),
            new Approval(22L, ORDER_ID + 1, ORDER_ID + 1, 32L, FROM, 1_100L, KRW)));
        given(queryPort.findOrders(List.of(ORDER_ID))).willReturn(List.of(new OrderAmounts(ORDER_ID, 1_000L, KRW, 100L, KRW, 1_100L, KRW)));
        given(queryPort.findLines(List.of(ORDER_ID))).willReturn(List.of(new Line(ORDER_ID, 51L, 61L, 71L, 4, 250L, KRW, 1_000L, KRW)));
        given(queryPort.findRecordedRefunds(List.of(ORDER_ID))).willReturn(List.of(
            new Refund(ORDER_ID, 81L, 31L, Claim.Type.RETURN, 230L, KRW, 20L, true),
            new Refund(ORDER_ID, 82L, 31L, Claim.Type.RETURN, 240L, KRW, 10L, false)));
        given(queryPort.findRecordedRefundLines(List.of(ORDER_ID))).willReturn(List.of(new RefundLine(81L, 51L, 1), new RefundLine(82L, 51L, 1)));

        var result = request().header(HttpHeaders.AUTHORIZATION, OPERATIONS).param("size", "1").exchange();

        assertThat(result).hasStatusOk().hasHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0]").asMap()
            .containsOnlyKeys("orderId", "paymentId", "approvedAt", "currency", "itemsAmount", "shippingFee", "totalAmount", "lines", "refunds");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].orderId").isEqualTo(Long.toString(ORDER_ID));
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].lines[0]").asMap()
            .containsOnlyKeys("lineId", "productId", "skuId", "quantity", "unitPrice", "lineAmount");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].refunds[0]").asMap()
            .containsOnlyKeys("claimId", "kind", "recordedRefund", "returnDeduction", "restockState", "lines");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].refunds[0].restockState").isEqualTo("UNKNOWN");
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].refunds[0].lines[0].restockedQuantity").isNull();
        assertThat(result).bodyJson().extractingPath("$.dataBody.orders[0].refunds[1].lines[0].restockedQuantity").asNumber().isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.dataBody.next.approvalId").isEqualTo("21");
        verifyNoInteractions(clock);
    }

    @Test
    void blocksMissingOrWrongServiceTokensAndInvalidCursorBeforeQuerying() {
        SecurityEnvelopeAssertions.assertEnvelope(request().exchange().getResponse(), SecurityErrorCode.SERVICE_UNAUTHORIZED);
        String other = TestServiceTokens.bearer("payment-service", SELF);
        SecurityEnvelopeAssertions.assertEnvelope(request().header(HttpHeaders.AUTHORIZATION, other).exchange().getResponse(), SecurityErrorCode.FORBIDDEN);
        var invalid = request().header(HttpHeaders.AUTHORIZATION, OPERATIONS).param("afterApprovalId", "21").exchange();
        assertThat(invalid).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(invalid).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_066");
        verifyNoInteractions(queryPort);
    }

    @Test
    void rejectsSubMicrosecondWindowBoundary() {
        var invalid = mvc.get().uri(PATH).param("from", "2026-12-01T00:00:00.000000001Z").param("to", TO)
            .header(HttpHeaders.AUTHORIZATION, OPERATIONS).exchange();
        assertThat(invalid).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(invalid).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("ORDER_066");
        verifyNoInteractions(queryPort);
    }

    private MockMvcTester.MockMvcRequestBuilder request() {
        return mvc.get().uri(PATH).param("from", FROM.toString()).param("to", TO);
    }
}
