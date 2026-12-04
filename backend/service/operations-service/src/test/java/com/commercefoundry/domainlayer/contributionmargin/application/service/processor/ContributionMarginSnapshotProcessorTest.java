package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static com.commercefoundry.shared.commerce.CurrencyCode.KRW;
import static com.commercefoundry.shared.commerce.CurrencyCode.USD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.Gap;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.OrderSource;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundLine;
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
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ContributionMarginSnapshotProcessorTest {

    private static final Instant AT = Instant.parse("2026-12-01T12:00:00.123456Z");
    private static final PaymentFee PROVISIONAL = new PaymentFee(FeeAvailability.PROVIDED, new Fee(FeeStatus.PROVISIONAL, 5L, KRW));

    private final ContributionMarginSourcesPort source = mock(ContributionMarginSourcesPort.class);
    private final ContributionMarginSnapshotProcessor processor = new ContributionMarginSnapshotProcessor(source);

    @BeforeEach
    void feeSource() {
        when(source.findPaymentFees(anyList())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            return ids.stream().collect(Collectors.toMap(Function.identity(), id -> PROVISIONAL));
        });
    }

    @Test
    @DisplayName("시각별 원가를 연결하고 SKU 누락·원가 미입력·명시적 0과 잠정 수수료를 보존한다")
    void combinesPointCostsAndFees() {
        var firstKey = new CostKey(10, AT);
        var secondKey = new CostKey(10, AT.plusSeconds(1));
        var zero = new Cost(Money.zero(KRW), AT.minusSeconds(1), AT.minusSeconds(1));
        when(source.findCosts(anyList())).thenReturn(Map.of(firstKey, new Costs(zero, null), secondKey, new Costs(null, null)));
        var orders = List.of(order(1, AT.plusNanos(900), facts(), line(1, 10)),
            order(2, AT.plusSeconds(1), facts(), line(2, 10), line(3, 11)));

        var result = processor.load(orders);

        verify(source).findCosts(List.of(firstKey, secondKey, new CostKey(11, AT.plusSeconds(1))));
        assertThat(result.getFirst().calculationInput().orElseThrow().lines().getFirst().goodsUnitCost()).isEqualTo(Money.zero(KRW));
        assertThat(result.getLast().costs()).containsOnlyKeys(secondKey);
        var input = result.getLast().calculationInput().orElseThrow();
        assertThat(input.lines().getFirst().skuId()).isEqualTo(10);
        assertThat(input.lines().getLast().skuId()).isNull();
        var totals = new ContributionMarginCalculator().calculate(List.of(input)).currencies().get(KRW);
        assertThat(totals.reasons()).contains(Reason.SKU_MISSING, Reason.GOODS_COST_MISSING, Reason.FEE_PROVISIONAL);
        assertThat(totals.pgFee()).isEqualTo(5);
    }

    @Test
    @DisplayName("동일 클레임·라인 재전달은 한 번 반영하고 다른 부분 환불은 누적한다")
    void deduplicatesPartialRefunds() {
        var cancellation = new RefundLine(50, 1, RefundKind.CANCELLATION, KRW, 1, null);
        var returned = new RefundLine(51, 1, RefundKind.RETURN, KRW, 2, 1L);
        var otherReturn = new RefundLine(52, 1, RefundKind.RETURN, KRW, 1, 0L);
        when(source.findCosts(anyList())).thenReturn(Map.of());
        var orders = List.of(order(1, AT, facts(cancellation, returned, cancellation, otherReturn, returned), line(1, 10)));

        var line = processor.load(orders).getFirst().calculationInput().orElseThrow().lines().getFirst();

        assertThat(line.canceled()).isEqualTo(1);
        assertThat(line.returned()).isEqualTo(3);
        assertThat(line.restocked()).isEqualTo(1);
        assertThat(processor.load(orders)).isEqualTo(processor.load(orders));
    }

    @Test
    @DisplayName("원천 미확보 및 반품 복원 미확정은 조회 결과를 보존하면서 계산을 차단한다")
    void refusesIncompleteOrderFacts() {
        when(source.findCosts(anyList())).thenReturn(Map.of());
        var unknown = new RefundLine(3, 1, RefundKind.RETURN, KRW, 1, null);
        var result = processor.load(List.of(order(1, AT, null), order(2, AT, facts(unknown), line(1, 10))));

        assertThat(result.getFirst().gaps()).containsExactlyInAnyOrder(Gap.ORDER_LINES_MISSING, Gap.REFUND_FACTS_MISSING);
        assertThat(result.getLast().gaps()).containsExactly(Gap.RETURN_RESTOCK_UNKNOWN);
        assertThat(result).allSatisfy(snapshot -> {
            assertThat(snapshot.calculationInput()).isEmpty();
            assertThat(snapshot.paymentFee()).isEqualTo(PROVISIONAL);
        });
    }

    @Test
    @DisplayName("스냅숏·환불 키 충돌, 통화 또는 원수량 불일치는 원천 호출 전에 거절한다")
    void rejectsContradictoryInputs() {
        var order = order(1, AT, facts(), line(1, 10));
        var first = new RefundLine(50, 1, RefundKind.RETURN, KRW, 4, 1L);
        var conflicting = new RefundLine(50, 1, RefundKind.RETURN, KRW, 4, 0L);
        var otherCurrency = new RefundLine(51, 1, RefundKind.RETURN, USD, 1, 0L);
        var overflow = new RefundLine(52, 1, RefundKind.CANCELLATION, KRW, 2, null);
        assertThatThrownBy(() -> processor.load(List.of(order, order))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(new OrderSource(2, order.paymentId(), AT, KRW, List.of(line(1, 10)), facts()), order)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(order(1, AT, facts(), line(1, 10), line(1, 20))))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(order(1, AT, facts(first, conflicting), line(1, 10))))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(order(1, AT, facts(otherCurrency), line(1, 10))))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(order(1, AT, facts(first, overflow), line(1, 10))))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> processor.load(List.of(order, order(2, AT, facts(), line(1, 10))))).isInstanceOf(IllegalArgumentException.class);
        var sameClaimOtherOrder = new RefundLine(50, 2, RefundKind.RETURN, KRW, 4, 1L);
        assertThatThrownBy(() -> processor.load(List.of(order(1, AT, facts(first), line(1, 10)),
            order(2, AT, facts(sameClaimOtherOrder), line(2, 10))))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(source);
    }

    @Test
    @DisplayName("마이크로초 정렬 후 같은 원가 키를 한 번만 조회하고 100개씩 나눈다")
    void deduplicatesAndBatchesSourceKeys() {
        List<Integer> costs = new ArrayList<>();
        List<Integer> fees = new ArrayList<>();
        when(source.findCosts(anyList())).thenAnswer(call -> {
            costs.add(call.<List<CostKey>>getArgument(0).size());
            return Map.of();
        });
        when(source.findPaymentFees(anyList())).thenAnswer(call -> {
            List<Long> ids = call.getArgument(0);
            fees.add(ids.size());
            return ids.stream().collect(Collectors.toMap(Function.identity(), id -> PROVISIONAL));
        });
        var orders = LongStream.rangeClosed(1, 102).mapToObj(id -> order(id, AT.plusNanos(id), facts(), line(id, Math.min(id, 101)))).toList();

        assertThat(processor.load(orders)).hasSize(102);
        assertThat(costs).containsExactly(100, 1);
        assertThat(fees).containsExactly(100, 2);
    }

    private static OrderSource order(long id, Instant at, RefundFacts facts, SaleLine... lines) {
        return new OrderSource(id, id + 1000, at, KRW, List.of(lines), facts);
    }

    private static SaleLine line(long id, long sku) {
        return new SaleLine(id, id + 100, sku, Money.of(100, KRW), 5);
    }

    private static RefundFacts facts(RefundLine... lines) {
        return new RefundFacts(List.of(lines), Money.zero(KRW), Money.zero(KRW));
    }
}
