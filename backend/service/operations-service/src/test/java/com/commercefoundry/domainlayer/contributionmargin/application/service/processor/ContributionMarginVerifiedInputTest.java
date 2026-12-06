package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.Line;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RecordedRefund;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RefundItem;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts.RestockState;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.Gap;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Cost;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginCalculator;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ContributionMarginVerifiedInputTest {

    private static final Instant AT = Instant.parse("2026-12-01T12:00:00.123456Z");
    private final ContributionMarginSourcesPort source = mock(ContributionMarginSourcesPort.class);
    private final ContributionMarginSnapshotProcessor processor = new ContributionMarginSnapshotProcessor(source);

    @Test
    @DisplayName("다중 라인 취소와 후속 반품의 클레임 금액을 한 번씩 반영해 #220 순액을 재현한다")
    void assemblesCheckedOrderAndDistributesOnlyConfirmedFee() {
        var cancellation = new RecordedRefund(50, RefundKind.CANCELLATION, Money.of(240, KRW), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(1, 1, null), new RefundItem(2, 1, null)));
        var returned = returned(51, 2, 190, 10, RestockState.NOT_REQUESTED, 0L, KRW);
        var replay = new RecordedRefund(50, RefundKind.CANCELLATION, Money.of(240, KRW), null, RestockState.NOT_APPLICABLE,
            cancellation.lines().reversed());
        var order = order(1, KRW, 700, 0, List.of(line(1, 11L, 100, 3, KRW), line(2, 12L, 200, 2, KRW)),
            List.of(cancellation, returned, replay, returned));
        var first = new CostKey(11, AT);
        var second = new CostKey(12, AT);
        when(source.findCosts(anyList())).thenReturn(Map.of(first, costs(30, 5, KRW), second, costs(40, 6, KRW)));
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.CONFIRMED, -7L, KRW)));

        var snapshot = processor.loadVerified(List.of(order)).getFirst();

        verify(source).findCosts(List.of(first, second));
        verify(source).findPaymentFees(List.of(101L));
        assertThat(snapshot.gaps()).isEmpty();
        assertThat(snapshot.order().refundFacts().lines()).hasSize(3);
        var totals = new ContributionMarginCalculator().calculate(List.of(snapshot.calculationInput().orElseThrow())).currencies().get(KRW);
        assertThat(totals.merchandiseNetSales()).isEqualTo(200);
        assertThat(totals.netShippingRevenue()).isEqualTo(60);
        assertThat(totals.returnDeductionRevenue()).isEqualTo(10);
        assertThat(totals.merchandiseNetSales() + totals.netShippingRevenue() + totals.returnDeductionRevenue()).isEqualTo(700 - 240 - 190);
        assertThat(totals.goodsCost()).isEqualTo(100);
        assertThat(totals.packagingCost()).isEqualTo(16);
        assertThat(totals.pgFee()).isEqualTo(-7);
        assertThat(totals.contributionMargin()).isEqualTo(91);
        assertThat(totals.reasons()).isEmpty();
    }

    @Test
    @DisplayName("원가 미입력·잠정 수수료·미확보 수수료·통화 불일치를 구별하고 확정 입력을 차단한다")
    void blocksMissingProvisionalAndForeignCurrencySources() {
        var first = new CostKey(11, AT);
        var second = new CostKey(12, AT);
        when(source.findCosts(anyList())).thenReturn(Map.of(first, new Costs(null, cost(0, USD)), second, costs(0, 0, KRW)));
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.PROVISIONAL, 4L, USD),
            102L, fee(FeeStatus.CONFIRMED, 0L, KRW)));
        var orders = List.of(
            order(1, USD, 100, 0, List.of(line(1, 11L, 100, 1, USD)), List.of()),
            order(2, USD, 100, 0, List.of(line(2, 12L, 100, 1, USD)), List.of()),
            order(3, USD, 100, 0, List.of(line(3, 12L, 100, 1, USD)), List.of()));

        var result = processor.loadVerified(orders);

        assertThat(result.get(0).gaps()).containsExactlyInAnyOrder(Gap.GOODS_COST_MISSING, Gap.FEE_PROVISIONAL);
        assertThat(result.get(0).paymentFee().fee().amount()).isEqualTo(4);
        assertThat(result.get(0).costs().get(first).packaging().amount()).isEqualTo(Money.zero(USD));
        assertThat(result.get(1).gaps()).containsExactlyInAnyOrder(Gap.GOODS_CURRENCY_MISMATCH, Gap.PACKAGING_CURRENCY_MISMATCH, Gap.FEE_CURRENCY_MISMATCH);
        assertThat(result.get(2).gaps()).contains(Gap.FEE_UNAVAILABLE);
        assertThat(result.get(2).paymentFee().availability()).isEqualTo(FeeAvailability.PAYMENT_OMITTED);
        assertThat(result).allSatisfy(snapshot -> assertThat(snapshot.calculationInput()).isEmpty());
    }

    @Test
    @DisplayName("SKU 식별자와 조회된 원가 스냅숏의 누락을 구별한다")
    void distinguishesAbsentSkuFromAbsentSnapshot() {
        when(source.findCosts(anyList())).thenReturn(Map.of());
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.CONFIRMED, 0L, USD),
            102L, fee(FeeStatus.CONFIRMED, 0L, USD)));
        var orders = List.of(
            order(1, USD, 100, 0, List.of(line(1, null, 100, 1, USD)), List.of()),
            order(2, USD, 100, 0, List.of(line(2, 11L, 100, 1, USD)), List.of()));

        var result = processor.loadVerified(orders);

        assertThat(result.getFirst().gaps()).containsExactlyInAnyOrder(Gap.SKU_MISSING, Gap.GOODS_COST_MISSING, Gap.PACKAGING_COST_MISSING);
        assertThat(result.getLast().gaps()).containsExactlyInAnyOrder(Gap.SKU_COST_SNAPSHOT_MISSING, Gap.GOODS_COST_MISSING, Gap.PACKAGING_COST_MISSING);
        assertThat(result).allSatisfy(snapshot -> assertThat(snapshot.calculationInput()).isEmpty());
    }

    @Test
    @DisplayName("재입고 미확인 반품은 입력을 차단하며 독립적으로 판정 가능한 원가 누락도 보존한다")
    void keepsUnverifiedRestockSeparateFromZero() {
        when(source.findCosts(anyList())).thenReturn(Map.of(new CostKey(11, AT), costs(30, 5, KRW)));
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.CONFIRMED, 0L, KRW),
            102L, fee(FeeStatus.CONFIRMED, 0L, KRW)));
        var unknown = order(1, KRW, 200, 0, List.of(line(1, 11L, 100, 1, KRW), line(3, 12L, 100, 1, KRW)),
            List.of(returned(51, 1, 100, 0, RestockState.UNKNOWN, null, KRW)));
        var notRestocked = order(2, KRW, 100, 0, List.of(line(2, 11L, 100, 1, KRW)),
            List.of(returned(52, 2, 100, 0, RestockState.NOT_REQUESTED, 0L, KRW)));

        var result = processor.loadVerified(List.of(unknown, notRestocked));

        assertThat(result.getFirst().gaps())
            .containsExactlyInAnyOrder(Gap.RETURN_RESTOCK_UNKNOWN, Gap.SKU_COST_SNAPSHOT_MISSING, Gap.GOODS_COST_MISSING, Gap.PACKAGING_COST_MISSING);
        assertThat(result.getFirst().calculationInput()).isEmpty();
        assertThat(result.getFirst().order().refundFacts().lines().getFirst().restockedQuantity()).isNull();
        var input = result.getLast().calculationInput().orElseThrow();
        assertThat(input.lines().getFirst().restocked()).isZero();
        assertThat(input.lines().getFirst().goodsUnitCost()).isEqualTo(Money.of(30, KRW));
    }

    @Test
    @DisplayName("전량 취소된 SKU는 비용 조회를 생략하고 확인된 0원 수수료로 입력을 만든다")
    void doesNotRequireCostsForCanceledSku() {
        var cancellation = new RecordedRefund(50, RefundKind.CANCELLATION, Money.of(100, KRW), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(1, 1, null)));
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.CONFIRMED, 0L, KRW)));
        var order = order(1, KRW, 100, 0, List.of(line(1, 11L, 100, 1, KRW)), List.of(cancellation));

        var snapshot = processor.loadVerified(List.of(order)).getFirst();
        var totals = new ContributionMarginCalculator().calculate(List.of(snapshot.calculationInput().orElseThrow())).currencies().get(KRW);

        verify(source).findPaymentFees(List.of(101L));
        verifyNoMoreInteractions(source);
        assertThat(snapshot.costs()).isEmpty();
        assertThat(totals.merchandiseNetSales()).isZero();
        assertThat(totals.reasons()).isEmpty();
    }

    @Test
    @DisplayName("같은 코호트의 KRW 확정 입력과 USD 잠정 수수료를 분리한다")
    void separatesCurrenciesAndBlocksProvisionalUsd() {
        when(source.findCosts(anyList())).thenReturn(Map.of(new CostKey(11, AT), costs(0, 0, KRW), new CostKey(12, AT), costs(0, 0, USD)));
        when(source.findPaymentFees(anyList())).thenReturn(Map.of(101L, fee(FeeStatus.CONFIRMED, 0L, KRW),
            102L, fee(FeeStatus.PROVISIONAL, 3L, USD)));
        var orders = List.of(
            order(1, KRW, 100, 10, List.of(line(1, 11L, 100, 1, KRW)), List.of()),
            order(2, USD, 100, 5, List.of(line(2, 12L, 100, 1, USD)), List.of()));

        var snapshots = processor.loadVerified(orders);

        var accepted = snapshots.getFirst().calculationInput().orElseThrow();
        assertThat(accepted.currency()).isEqualTo(KRW);
        assertThat(accepted.netShippingRevenue()).isEqualTo(Money.of(10, KRW));
        assertThat(snapshots.getLast().order().refundFacts().netShippingRevenue()).isEqualTo(Money.of(5, USD));
        assertThat(snapshots.getLast().gaps()).containsExactly(Gap.FEE_PROVISIONAL);
        assertThat(snapshots.getLast().calculationInput()).isEmpty();
    }

    @Test
    @DisplayName("원주문·확정 환불의 통화·수량·중복 키 불일치를 조회 전에 거절한다")
    void rejectsInvalidOrderAndRefundEvidenceBeforeLookup() {
        var line = line(1, 11L, 100, 2, USD);
        var valid = returned(51, 1, 100, 0, RestockState.NOT_REQUESTED, 0L);
        var conflict = returned(51, 1, 99, 0, RestockState.NOT_REQUESTED, 0L);
        var conflictLine = new RecordedRefund(51, RefundKind.RETURN, Money.of(100, USD), Money.zero(USD), RestockState.NOT_REQUESTED,
            List.of(new RefundItem(1, 2, 0L)));
        var overQuantity = new RecordedRefund(52, RefundKind.RETURN, Money.zero(USD), Money.zero(USD), RestockState.NOT_REQUESTED,
            List.of(new RefundItem(1, 2, 0L)));
        var wrongCurrency = new RecordedRefund(51, RefundKind.RETURN, Money.of(100, KRW), Money.zero(USD), RestockState.NOT_REQUESTED,
            List.of(new RefundItem(1, 1, 0L)));
        var invalidRestock = returned(51, 1, 100, 0, RestockState.UNKNOWN, 0L);
        var unavailablePositiveRestock = returned(51, 1, 100, 0, RestockState.NOT_REQUESTED, 1L);
        var wrongTotal = new ContributionMarginOrderFacts(1, 101, AT, USD, Money.of(200, USD), Money.zero(USD), Money.of(201, USD),
            List.of(line), List.of());
        var invalidOrders = List.of(
            order(1, USD, 200, 0, List.of(line), List.of(valid, conflict)),
            order(1, USD, 200, 0, List.of(line), List.of(valid, conflictLine)),
            order(1, USD, 200, 0, List.of(line), List.of(valid, overQuantity)),
            order(1, USD, 200, 0, List.of(line), List.of(wrongCurrency)),
            order(1, USD, 200, 0, List.of(line), List.of(invalidRestock)),
            order(1, USD, 200, 0, List.of(line), List.of(unavailablePositiveRestock)),
            order(1, USD, 200, 0, List.of(line), List.of(returned(51, 2, 100, 0, RestockState.NOT_REQUESTED, 0L))),
            order(1, USD, 200, 0, List.of(line(1, 11L, 200, 1, KRW)), List.of()), wrongTotal);

        for (var invalid : invalidOrders) {
            assertThatThrownBy(() -> processor.loadVerified(List.of(invalid))).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(source);
    }

    @Test
    @DisplayName("동일한 클레임 헤더에 서로 다른 환불 라인 목록을 합치지 않는다")
    void rejectsClaimReplayWithDifferentLineMembership() {
        var first = returned(51, 1, 100, 0, RestockState.NOT_REQUESTED, 0L);
        var otherLine = returned(51, 2, 100, 0, RestockState.NOT_REQUESTED, 0L);
        var order = order(1, USD, 300, 0,
            List.of(line(1, 11L, 100, 1, USD), line(2, 12L, 100, 1, USD), line(3, 13L, 100, 1, USD)), List.of(first, otherLine));

        assertThatThrownBy(() -> processor.loadVerified(List.of(order))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("클레임");
        verifyNoInteractions(source);
    }

    @Test
    @DisplayName("전량 환불 후 근거 없는 잔액을 배송비로 인정하지 않는다")
    void rejectsRemainingBalanceAfterAllQuantitiesRefunded() {
        var line = line(1, 11L, 100, 1, USD);
        var returned = returned(51, 1, 50, 10, RestockState.NOT_REQUESTED, 0L);
        var cancellation = new RecordedRefund(52, RefundKind.CANCELLATION, Money.of(75, USD), null, RestockState.NOT_APPLICABLE,
            List.of(new RefundItem(1, 1, null)));

        for (var refund : List.of(returned, cancellation)) {
            var order = order(1, USD, 100, 0, List.of(line), List.of(refund));
            assertThatThrownBy(() -> processor.loadVerified(List.of(order))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("잔액");
        }
        verifyNoInteractions(source);
    }

    @Test
    @DisplayName("미정 할인 배분과 입증할 수 없는 순배송비를 계산 입력에서 거절한다")
    void rejectsAmountsOutsideVerifiedPolicy() {
        var line = line(1, 11L, 100, 2, USD);
        var discount = order(1, USD, 190, 0, List.of(new Line(line.sale(), Money.of(190, USD))), List.of());
        var negativeShipping = order(1, USD, 200, 0, List.of(line),
            List.of(returned(51, 1, 150, 0, RestockState.NOT_REQUESTED, 0L)));

        assertThatThrownBy(() -> processor.loadVerified(List.of(discount))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("v1");
        assertThatThrownBy(() -> processor.loadVerified(List.of(negativeShipping))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("순배송비");
        verifyNoInteractions(source);
    }

    private static ContributionMarginOrderFacts order(long id, CurrencyCode currency, long items, long shipping, List<Line> lines,
        List<RecordedRefund> refunds) {
        return new ContributionMarginOrderFacts(id, 100 + id, AT, currency, Money.of(items, currency), Money.of(shipping, currency),
            Money.of(items + shipping, currency), lines, refunds);
    }

    private static Line line(long id, Long sku, long unitPrice, long quantity, CurrencyCode currency) {
        var unit = Money.of(unitPrice, currency);
        return new Line(new SaleLine(id, id + 20, sku, unit, quantity), unit.times(quantity));
    }

    private static RecordedRefund returned(long claimId, long lineId, long refund, long deduction, RestockState state, Long restocked) {
        return returned(claimId, lineId, refund, deduction, state, restocked, USD);
    }

    private static RecordedRefund returned(long claimId, long lineId, long refund, long deduction, RestockState state, Long restocked,
        CurrencyCode currency) {
        return new RecordedRefund(claimId, RefundKind.RETURN, Money.of(refund, currency), Money.of(deduction, currency), state,
            List.of(new RefundItem(lineId, 1, restocked)));
    }

    private static Costs costs(long goods, long packaging, CurrencyCode currency) {
        return new Costs(cost(goods, currency), cost(packaging, currency));
    }

    private static Cost cost(long amount, CurrencyCode currency) {
        return new Cost(Money.of(amount, currency), AT.minusSeconds(1), AT.minusSeconds(1));
    }

    private static PaymentFee fee(FeeStatus status, Long amount, CurrencyCode currency) {
        return new PaymentFee(FeeAvailability.PROVIDED, new Fee(status, amount, currency));
    }
}
