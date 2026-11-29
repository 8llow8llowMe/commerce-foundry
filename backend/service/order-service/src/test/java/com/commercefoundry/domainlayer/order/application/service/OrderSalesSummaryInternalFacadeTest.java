package com.commercefoundry.domainlayer.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderSalesSummaryInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.OrderSalesSummaryQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import com.commercefoundry.shared.commerce.ShippingScope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** 리포트용 주문 매출 집계(#220) Facade · Processor — 저장소 포트만 목이다. 기간 · 상품 상한 · 그룹 조합 · 집계 불가 판정 · DB 실패 503. */
class OrderSalesSummaryInternalFacadeTest {

    private static final Instant FROM = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-02T00:00:00Z");
    private static final OrderSalesSummaryCommand DAY = new OrderSalesSummaryCommand(FROM, TO);

    private final OrderSalesSummaryQueryPort port = mock(OrderSalesSummaryQueryPort.class);
    private final OrderSalesSummaryInternalFacade facade = new OrderSalesSummaryInternalFacade(new OrderSalesSummaryProcessor(port),
        new OrderSalesSummaryInternalPresenter());

    private static Money krw(long amount) {
        return Money.of(amount, CurrencyCode.KRW);
    }

    private static Money usd(long amount) {
        return Money.of(amount, CurrencyCode.USD);
    }

    private static List<OrderSalesProductQueryResult> products(long count) {
        return LongStream.rangeClosed(1, count).mapToObj(id -> new OrderSalesProductQueryResult(id, "상품" + id, 1, krw(1), 1)).toList();
    }

    private static void assertCode(Runnable call, OrderErrorCode expected) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(expected);
            assertThat(exception).hasMessageNotContaining("PRIVATE");
        });
    }

    @Test
    void combinesGroupsWithRefundsAndClaimCountsByCurrencyAndScope() {
        when(port.findPaidOrderGroups(FROM, TO)).thenReturn(List.of(
            new OrderSalesGroupQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, 3, krw(60_000), krw(9_000), krw(69_000)),
            new OrderSalesGroupQueryResult(CurrencyCode.KRW, ShippingScope.INTERNATIONAL, 1, krw(20_000), krw(25_000), krw(45_000)),
            new OrderSalesGroupQueryResult(CurrencyCode.USD, ShippingScope.INTERNATIONAL, 1, usd(5_000), usd(2_500), usd(7_500))));
        when(port.findRecordedRefunds(FROM, TO)).thenReturn(List.of(
            new OrderSalesRefundQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, CurrencyCode.KRW, 9_000),
            new OrderSalesRefundQueryResult(CurrencyCode.USD, ShippingScope.INTERNATIONAL, CurrencyCode.USD, 7_500)));
        when(port.findClaimOrderCounts(FROM, TO)).thenReturn(List.of(
            new OrderSalesClaimCountQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, Claim.Type.CANCELLATION, 2),
            new OrderSalesClaimCountQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, Claim.Type.RETURN, 1),
            new OrderSalesClaimCountQueryResult(CurrencyCode.USD, ShippingScope.INTERNATIONAL, Claim.Type.CANCELLATION, 1)));

        var response = facade.summarize(DAY);

        assertThat(response.from()).isEqualTo(FROM);
        assertThat(response.to()).isEqualTo(TO);
        assertThat(response.definitionVersion()).isEqualTo("v1");
        assertThat(response.groups()).hasSize(3);
        var krwDomestic = response.groups().get(0);
        assertThat(krwDomestic.shippingScope()).isEqualTo("DOMESTIC");
        assertThat(krwDomestic.grossAmount().amount()).isEqualTo(69_000);
        assertThat(krwDomestic.refundedAmount().amount()).isEqualTo(9_000);
        assertThat(krwDomestic.netAmount().amount()).isEqualTo(60_000);
        assertThat(krwDomestic.cancellationOrderCount()).isEqualTo(2);
        assertThat(krwDomestic.returnOrderCount()).isEqualTo(1);
        var krwInternational = response.groups().get(1);
        assertThat(krwInternational.refundedAmount().amount()).as("환불 기록이 없는 묶음은 0").isZero();
        assertThat(krwInternational.refundedAmount().currency()).isEqualTo("KRW");
        assertThat(krwInternational.netAmount().amount()).isEqualTo(45_000);
        assertThat(krwInternational.cancellationOrderCount()).isZero();
        assertThat(krwInternational.returnOrderCount()).isZero();
        var usdInternational = response.groups().get(2);
        assertThat(usdInternational.netAmount().amount()).as("전액 환불이면 순매출 0").isZero();
        assertThat(usdInternational.netAmount().currency()).isEqualTo("USD");
        assertThat(response.products()).isEmpty();
        assertThat(response.productsTruncated()).isFalse();
    }

    @Test
    void exactly31DaysIsAllowed() {
        var response = facade.summarize(new OrderSalesSummaryCommand(FROM, FROM.plus(Duration.ofDays(31))));

        assertThat(response.groups()).isEmpty();
    }

    @Test
    void productsAreCappedAt1000PerCurrencyWithTruncationFlagFromOneExtraRow() {
        when(port.findProducts(FROM, TO, CurrencyCode.KRW, 1001)).thenReturn(products(1001));
        when(port.findProducts(FROM, TO, CurrencyCode.USD, 1001)).thenReturn(List.of(
            new OrderSalesProductQueryResult(9001L, "Product9001", 1, Money.of(1, CurrencyCode.USD), 1)));
        var truncated = facade.summarize(DAY);
        // KRW 가 상한에서 잘려도 USD 행은 따로 상한을 받아 빠지지 않는다 — 통화 코드순으로 잇는다
        assertThat(truncated.products()).hasSize(1001);
        assertThat(truncated.products().get(999).productId()).isEqualTo("1000");
        assertThat(truncated.products().getLast().productId()).isEqualTo("9001");
        assertThat(truncated.productsTruncated()).isTrue();

        when(port.findProducts(FROM, TO, CurrencyCode.KRW, 1001)).thenReturn(products(1000));
        var exact = facade.summarize(DAY);
        assertThat(exact.products()).hasSize(1001);
        assertThat(exact.productsTruncated()).isFalse();
        verify(port, times(2)).findProducts(FROM, TO, CurrencyCode.KRW, 1001);
        verify(port, times(2)).findProducts(FROM, TO, CurrencyCode.USD, 1001);
    }

    @Test
    void invalidPeriodFailsBeforeQuery() {
        for (var command : List.of(new OrderSalesSummaryCommand(FROM, FROM), new OrderSalesSummaryCommand(TO, FROM),
            new OrderSalesSummaryCommand(FROM, FROM.plus(Duration.ofDays(31)).plusNanos(1000)), new OrderSalesSummaryCommand(null, TO),
            new OrderSalesSummaryCommand(FROM, null))) {
            assertCode(() -> facade.summarize(command), OrderErrorCode.SALES_SUMMARY_PERIOD_INVALID);
        }
        verifyNoInteractions(port);
    }

    @Test
    void refundCurrencyDifferentFromOrderCurrencyFailsWholeSummary() {
        when(port.findPaidOrderGroups(FROM, TO)).thenReturn(List.of(
            new OrderSalesGroupQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, 1, krw(20_000), krw(3_000), krw(23_000))));
        when(port.findRecordedRefunds(FROM, TO)).thenReturn(List.of(
            new OrderSalesRefundQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, CurrencyCode.USD, 100)));
        assertCode(() -> facade.summarize(DAY), OrderErrorCode.SALES_SUMMARY_INCONSISTENT);

        when(port.findRecordedRefunds(FROM, TO)).thenReturn(List.of(new OrderSalesRefundQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, null, 0)));
        assertCode(() -> facade.summarize(DAY), OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
    }

    @Test
    void refundOverGrossOrClaimGroupWithoutPaidGroupFails() {
        when(port.findPaidOrderGroups(FROM, TO)).thenReturn(List.of(
            new OrderSalesGroupQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, 1, krw(20_000), krw(3_000), krw(23_000))));
        when(port.findRecordedRefunds(FROM, TO)).thenReturn(List.of(
            new OrderSalesRefundQueryResult(CurrencyCode.KRW, ShippingScope.DOMESTIC, CurrencyCode.KRW, 23_001)));
        assertCode(() -> facade.summarize(DAY), OrderErrorCode.SALES_SUMMARY_INCONSISTENT);

        when(port.findRecordedRefunds(FROM, TO)).thenReturn(List.of());
        when(port.findClaimOrderCounts(FROM, TO)).thenReturn(List.of(
            new OrderSalesClaimCountQueryResult(CurrencyCode.USD, ShippingScope.DOMESTIC, Claim.Type.RETURN, 1)));
        assertCode(() -> facade.summarize(DAY), OrderErrorCode.SALES_SUMMARY_INCONSISTENT);
    }

    @Test
    void dataAccessOrTransactionFailureBecomesUnavailableWithoutCause() {
        // 다시 스텁할 때 앞 스텁의 예외가 튀지 않게 doThrow 로 건다.
        doThrow(new DataAccessResourceFailureException("PRIVATE db detail")).when(port).findPaidOrderGroups(any(), any());
        assertThatThrownBy(() -> facade.summarize(DAY)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.SALES_SUMMARY_UNAVAILABLE);
            assertThat(exception).hasNoCause().hasMessageNotContaining("PRIVATE");
        });

        doThrow(new CannotCreateTransactionException("PRIVATE tx detail")).when(port).findPaidOrderGroups(any(), any());
        assertThatThrownBy(() -> facade.summarize(DAY)).isInstanceOfSatisfying(OrderException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.SALES_SUMMARY_UNAVAILABLE);
            assertThat(exception).hasNoCause().hasMessageNotContaining("PRIVATE");
        });
    }
}
