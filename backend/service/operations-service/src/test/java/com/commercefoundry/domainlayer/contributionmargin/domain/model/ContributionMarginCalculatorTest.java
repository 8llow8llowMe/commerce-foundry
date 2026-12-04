package com.commercefoundry.domainlayer.contributionmargin.domain.model;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Line;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.ProductKey;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Status;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ContributionMarginCalculatorTest {

    private final ContributionMarginCalculator calculator = new ContributionMarginCalculator();

    @Test
    @DisplayName("확정 취소·반품은 매출에서 차감하고 실제 재입고만 상품 원가를 환입한다")
    void partialRefundsAndRestocking() {
        var line = new Line(1, 10, 100L, Money.of(1000, KRW), 5, 1, 2, 1, Money.of(300, KRW), Money.of(50, KRW));
        var order = new ContributionMarginOrder(1, 11, KRW, List.of(line), confirmed(90, KRW), Money.of(300, KRW), Money.of(200, KRW));

        var result = calculator.calculate(List.of(order));
        var totals = result.currencies().get(KRW);
        assertThat(totals.merchandiseNetSales()).isEqualTo(2000);
        assertThat(totals.goodsCost()).isEqualTo(900);
        assertThat(totals.packagingCost()).isEqualTo(200);
        assertThat(totals.pgFee()).isEqualTo(90);
        assertThat(totals.contributionMargin()).isEqualTo(810);
        assertThat(totals.status()).isEqualTo(Status.COMPLETE);
        assertThat(result.orders().getFirst().totals()).isEqualTo(totals);
        assertThat(totals.netShippingRevenue()).isEqualTo(300);
        assertThat(totals.returnDeductionRevenue()).isEqualTo(200);
        // #220 비교 산식의 합성 예: 승인 총액 5300, 확정 환불액 2800.
        assertThat(totals.merchandiseNetSales() + totals.netShippingRevenue() + totals.returnDeductionRevenue()).isEqualTo(5300 - 2800);
        assertThat(result.products().get(new ProductKey(10, KRW)).netShippingRevenue()).isZero();
        assertThat(result.products().get(new ProductKey(10, KRW)).returnDeductionRevenue()).isZero();
        assertThat(calculator.calculate(List.of(order))).isEqualTo(result);
    }

    @Test
    @DisplayName("부분취소로 재부과된 배송비는 #220 순매출 대조에만 포함한다")
    void shippingRechargedAfterCancellation() {
        var canceled = new Line(1, 10, 100L, Money.of(40000, KRW), 1, 1, 0, 0, null, null);
        var remaining = line(2, 20, 20000, KRW);
        var order = new ContributionMarginOrder(1, 11, KRW, List.of(canceled, remaining), confirmed(0, KRW), Money.of(3000, KRW), Money.zero(KRW));

        var totals = calculator.calculate(List.of(order)).currencies().get(KRW);

        assertThat(totals.merchandiseNetSales() + totals.netShippingRevenue() + totals.returnDeductionRevenue()).isEqualTo(60000 - 37000);
        assertThat(totals.contributionMargin()).isEqualTo(20000);
    }

    @Test
    @DisplayName("미입력과 타 통화 원가를 구분하고 잠정 수수료는 금액과 사유를 보존한다")
    void incompleteTakesPrecedenceWithoutLosingProvisionalFee() {
        var line = new Line(1, 10, 100L, Money.of(500, USD), 1, 0, 0, 0, null, Money.of(10, KRW));
        var input = order(1, USD, new Fee(FeeStatus.PROVISIONAL, 25L, USD), line);

        var totals = calculator.calculate(List.of(input)).currencies().get(USD);

        assertThat(totals.status()).isEqualTo(Status.INCOMPLETE);
        assertThat(totals.reasons()).containsExactlyInAnyOrder(Reason.GOODS_COST_MISSING, Reason.PACKAGING_CURRENCY_MISMATCH, Reason.FEE_PROVISIONAL);
        assertThat(totals.contributionMargin()).isEqualTo(475);
    }

    @Test
    @DisplayName("원가·수수료 확정 0과 미확보를 구분하고 상품·통화 합계를 격리한다")
    void confirmedZeroAndUnavailable() {
        var krw = order(1, KRW, confirmed(0, KRW), line(1, 10, 200, KRW));
        var usd = order(2, USD, new Fee(FeeStatus.UNAVAILABLE, null, null), line(2, 10, 200, USD));
        var usdProvisional = order(3, USD, new Fee(FeeStatus.PROVISIONAL, 0L, USD), line(3, 20, 1, USD));

        var result = calculator.calculate(List.of(krw, usd, usdProvisional));

        assertThat(result.products()).containsKeys(new ProductKey(10, KRW), new ProductKey(10, USD), new ProductKey(20, USD));
        assertThat(result.currencies().get(KRW).status()).isEqualTo(Status.COMPLETE);
        assertThat(result.currencies().get(KRW).contributionMargin()).isEqualTo(200);
        assertThat(result.currencies().get(USD).contributionMargin()).isEqualTo(201);
        assertThat(result.currencies().get(USD).reasons()).containsExactlyInAnyOrder(Reason.FEE_UNAVAILABLE, Reason.FEE_PROVISIONAL);
        assertThat(result.orders().get(1).totals().status()).isEqualTo(Status.INCOMPLETE);
        assertThat(result.orders().get(2).totals().status()).isEqualTo(Status.ESTIMATED);
    }

    @ParameterizedTest
    @ValueSource(longs = {2, -2})
    @DisplayName("순수수료의 부호와 합을 보존하며 나머지 동률은 라인 ID로 푼다")
    void signedFeeAllocation(long fee) {
        var line1 = line(1, 10, 100, KRW);
        var line2 = line(2, 20, 100, KRW);
        var line3 = line(3, 30, 100, KRW);
        var result = calculator.calculate(List.of(order(1, KRW, confirmed(fee, KRW), line3, line2, line1)));

        assertThat(result.products().get(new ProductKey(10, KRW)).pgFee()).isEqualTo(fee / 2);
        assertThat(result.products().get(new ProductKey(20, KRW)).pgFee()).isEqualTo(fee / 2);
        assertThat(result.products().get(new ProductKey(30, KRW)).pgFee()).isZero();
        assertThat(result.currencies().get(KRW).pgFee()).isEqualTo(fee);
        assertThat(calculator.calculate(List.of(order(1, KRW, confirmed(fee, KRW), line1, line2, line3)))).isEqualTo(result);
    }

    @Test
    @DisplayName("수수료 잔여 단위는 원 주문 줄 금액 비율의 큰 나머지부터 배정한다")
    void largerRemainderWinsBeforeLineId() {
        var result = calculator.calculate(List.of(order(1, KRW, confirmed(1, KRW), line(1, 10, 1, KRW), line(2, 20, 2, KRW))));

        assertThat(result.products().get(new ProductKey(10, KRW)).pgFee()).isZero();
        assertThat(result.products().get(new ProductKey(20, KRW)).pgFee()).isOne();
    }

    @Test
    @DisplayName("전량 취소 후에도 최초 줄 금액으로 수수료 환급을 배정하고 필요 없는 원가를 요구하지 않는다")
    void fullyCanceledOrderKeepsFeeRefund() {
        var line = new Line(1, 10, 100L, Money.of(1000, KRW), 2, 2, 0, 0, null, null);
        var totals = calculator.calculate(List.of(order(1, KRW, confirmed(-25, KRW), line))).products().get(new ProductKey(10, KRW));

        assertThat(totals.status()).isEqualTo(Status.COMPLETE);
        assertThat(totals.pgFee()).isEqualTo(-25);
        assertThat(totals.contributionMargin()).isEqualTo(25);
    }

    @Test
    @DisplayName("분모 0인 줄의 수수료는 상품에 임의 배분하지 않고 주문·통화에서 보존한다")
    void unallocatedFee() {
        var input = order(1, KRW, confirmed(20, KRW), line(1, 10, 0, KRW));
        var result = calculator.calculate(List.of(input));

        var product = result.products().get(new ProductKey(10, KRW));
        assertThat(product.pgFee()).isZero();
        assertThat(product.reasons()).containsExactly(Reason.FEE_NOT_ALLOCATED);
        var currency = result.currencies().get(KRW);
        assertThat(currency.pgFee()).isEqualTo(20);
        assertThat(currency.unallocatedFee()).isEqualTo(20);
        assertThat(currency.contributionMargin()).isEqualTo(-20);
        assertThat(currency.status()).isEqualTo(Status.COMPLETE);
        var zeroFee = calculator.calculate(List.of(order(1, KRW, confirmed(0, KRW), line(1, 10, 0, KRW))));
        assertThat(zeroFee.products().get(new ProductKey(10, KRW)).status()).isEqualTo(Status.COMPLETE);
    }

    @Test
    @DisplayName("SKU를 확인하지 못한 라인과 비용 통화 불일치의 미완성 사유를 보존한다")
    void missingSkuAndFeeCurrencyMismatch() {
        var line = new Line(1, 10, null, Money.of(500, USD), 1, 0, 0, 0, null, null);
        var fee = new Fee(FeeStatus.PROVISIONAL, 400L, KRW);
        var totals = calculator.calculate(List.of(order(1, USD, fee, line))).currencies().get(USD);

        assertThat(totals.pgFee()).isZero();
        assertThat(totals.reasons()).containsExactlyInAnyOrder(
            Reason.SKU_MISSING, Reason.GOODS_COST_MISSING, Reason.PACKAGING_COST_MISSING, Reason.FEE_CURRENCY_MISMATCH, Reason.FEE_PROVISIONAL);
    }

    @Test
    @DisplayName("새 스냅숏으로 다시 계산하면 직전 결과에 환불·수수료를 누적하지 않는다")
    void recomputesFromCurrentSnapshot() {
        var prior = order(1, KRW, new Fee(FeeStatus.PROVISIONAL, 10L, KRW), line(1, 10, 100, KRW));
        var returnedLine = new Line(1, 10, 100L, Money.of(100, KRW), 1, 0, 1, 1, Money.zero(KRW), Money.zero(KRW));
        var updated = order(1, KRW, confirmed(3, KRW), returnedLine);

        var first = calculator.calculate(List.of(prior));
        var second = calculator.calculate(List.of(updated));

        assertThat(first.currencies().get(KRW).contributionMargin()).isEqualTo(90);
        assertThat(first.currencies().get(KRW).status()).isEqualTo(Status.ESTIMATED);
        assertThat(second.currencies().get(KRW).contributionMargin()).isEqualTo(-3);
        assertThat(second.currencies().get(KRW).status()).isEqualTo(Status.COMPLETE);
        assertThat(calculator.calculate(List.of(updated))).isEqualTo(second);
    }

    @Test
    @DisplayName("정산되지 않은 모순 수량과 통화가 다른 매출, 결제·주문·라인 중복을 거절한다")
    void inconsistentInputs() {
        Money price = Money.of(100, KRW);
        var line = line(1, 10, 100, KRW);
        var baseOrder = order(1, KRW, confirmed(0, KRW), line);
        var samePayment = new ContributionMarginOrder(2, baseOrder.paymentId(), KRW, List.of(line), confirmed(0, KRW), Money.zero(KRW), Money.zero(KRW));

        assertThatThrownBy(() -> new Line(1, 10, 100L, price, 1, 1, 1, 0, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Line(1, 10, 100L, price, 1, 0, 0, 1, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> order(1, USD, confirmed(0, USD), line)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculator.calculate(List.of(baseOrder, baseOrder))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculator.calculate(List.of(baseOrder, samePayment))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> calculator.calculate(List.of(order(1, KRW, confirmed(0, KRW), line, line)))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("오버플로를 거절하고 음수 수수료의 long 경계와 합산 순서에 의존하지 않는다")
    void arithmeticBoundaries() {
        var canceled = new Line(1, 10, 100L, Money.of(1, KRW), 1, 1, 0, 0, null, null);
        var returned = new Line(2, 10, 100L, Money.of(1, KRW), 1, 0, 1, 0, Money.of(1, KRW), Money.zero(KRW));
        var refund = order(1, KRW, confirmed(Long.MIN_VALUE, KRW), returned);
        var charge = order(2, KRW, confirmed(Long.MAX_VALUE, KRW), canceled);
        var extra = order(3, KRW, confirmed(10, KRW), canceled);

        assertThat(calculator.calculate(List.of(refund)).currencies().get(KRW).contributionMargin()).isEqualTo(Long.MAX_VALUE);
        assertThat(calculator.calculate(List.of(charge, extra, refund)).currencies().get(KRW).pgFee()).isEqualTo(9);
        assertThatThrownBy(() -> calculator.calculate(List.of(refund, order(4, KRW, confirmed(-1, KRW), canceled))))
            .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> calculator.calculate(List.of(
            order(5, KRW, confirmed(0, KRW), line(1, 10, Long.MAX_VALUE, KRW), line(2, 10, 1, KRW)))))
            .isInstanceOf(ArithmeticException.class);
    }

    private static Fee confirmed(long fee, CurrencyCode currency) {
        return new Fee(FeeStatus.CONFIRMED, fee, currency);
    }

    private static Line line(long lineId, long productId, long price, CurrencyCode currency) {
        return new Line(lineId, productId, productId * 10, Money.of(price, currency), 1, 0, 0, 0, Money.zero(currency), Money.zero(currency));
    }

    private static ContributionMarginOrder order(long orderId, CurrencyCode currency, Fee fee, Line... lines) {
        return new ContributionMarginOrder(orderId, orderId + 10, currency, List.of(lines), fee, Money.zero(currency), Money.zero(currency));
    }
}
