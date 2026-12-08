package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.Gap;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.OrderSource;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundKind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.RefundLine;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot.SaleLine;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Cost;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.CostKey;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.Costs;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.FeeAvailability;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginSnapshotProcessor {

    private static final PaymentFee OMITTED_FEE = new PaymentFee(FeeAvailability.PAYMENT_OMITTED, new Fee(FeeStatus.UNAVAILABLE, null, null));
    private static final Runnable NO_CHECKPOINT = () -> {};

    private final ContributionMarginSourcesPort sources;

    /** 주문 소유 원자료로 확정 계산 입력을 조립하고, 차단된 주문도 원천과 사유를 함께 반환한다. */
    public List<ContributionMarginSourceSnapshot> loadVerified(List<ContributionMarginOrderFacts> orders) {
        List<OrderSource> orderSources = List.copyOf(orders).stream().map(ContributionMarginOrderFacts::toOrderSource).toList();
        return load(orderSources, LoadMode.VERIFIED, NO_CHECKPOINT);
    }

    public List<ContributionMarginSourceSnapshot> load(List<OrderSource> orders) {
        return load(orders, LoadMode.PREPARED, NO_CHECKPOINT);
    }

    /** 주문·환불 근거가 완전한 코호트의 비용 결측·잠정은 기존 계산기의 상태로 표현한다. */
    List<ContributionMarginOrder> loadForReport(List<ContributionMarginOrderFacts> orders, Runnable checkpoint) {
        List<OrderSource> orderSources = List.copyOf(orders).stream().map(ContributionMarginOrderFacts::toOrderSource).toList();
        return load(orderSources, LoadMode.REPORT, checkpoint).stream()
            .map(snapshot -> snapshot.calculationInput().orElseThrow(() -> new ContributionMarginSourceFailure(Kind.REJECTED))).toList();
    }

    private List<ContributionMarginSourceSnapshot> load(List<OrderSource> orders, LoadMode mode, Runnable checkpoint) {
        Set<Long> orderIds = new HashSet<>();
        Set<Long> lineIds = new HashSet<>();
        Set<Long> paymentIds = new LinkedHashSet<>();
        Set<CostKey> costKeys = new LinkedHashSet<>();
        Map<Long, Long> claimOrders = new HashMap<>();
        List<PreparedOrder> prepared = new ArrayList<>();
        for (OrderSource order : List.copyOf(orders)) {
            if (!orderIds.add(order.orderId()) || !paymentIds.add(order.paymentId())) {
                throw new IllegalArgumentException("스냅숏 주문 또는 승인 결제가 중복되었습니다");
            }
            var input = prepare(order, lineIds, claimOrders, mode != LoadMode.PREPARED);
            if (mode == LoadMode.REPORT && !input.gaps().isEmpty()) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }
            costKeys.addAll(input.costKeys());
            prepared.add(input);
        }

        Map<CostKey, Costs> costs = fetchBatches(List.copyOf(costKeys), sources::findCosts, checkpoint);
        Map<Long, PaymentFee> fees = fetchBatches(List.copyOf(paymentIds), sources::findPaymentFees, checkpoint);
        return prepared.stream().map(input -> assemble(input, costs, fees.getOrDefault(input.order().paymentId(), OMITTED_FEE), mode)).toList();
    }

    private static void verifySources(PreparedOrder input, Map<CostKey, Costs> orderCosts, PaymentFee paymentFee) {
        Set<Gap> gaps = input.gaps();
        OrderSource order = input.order();
        var currency = order.currency();
        var fee = paymentFee.fee();
        if (fee.status() == FeeStatus.UNAVAILABLE || paymentFee.availability() != FeeAvailability.PROVIDED) {
            gaps.add(Gap.FEE_UNAVAILABLE);
        } else {
            if (fee.status() == FeeStatus.PROVISIONAL) {
                gaps.add(Gap.FEE_PROVISIONAL);
            }
            if (fee.currency() != currency) {
                gaps.add(Gap.FEE_CURRENCY_MISMATCH);
            }
        }
        for (SaleLine line : order.lines()) {
            var quantities = input.refunds().getOrDefault(line.lineId(), new Quantities());
            long uncanceled = line.quantity() - quantities.canceled;
            if (uncanceled == 0) {
                continue;
            }
            Costs match = findLineCosts(order, line, orderCosts);
            if (match == null) {
                gaps.add(line.skuId() == null ? Gap.SKU_MISSING : Gap.SKU_COST_SNAPSHOT_MISSING);
            }
            // 재입고 수량이 미확정이어도 그 수량 전부를 복원했을 때 확실히 필요한 원가는 확인할 수 있다.
            long minimumGoodsQuantity = uncanceled - quantities.restocked - quantities.restockUnknown;
            verifyCost(amount(match == null ? null : match.goods()), minimumGoodsQuantity, currency, gaps,
                Gap.GOODS_COST_MISSING, Gap.GOODS_CURRENCY_MISMATCH);
            verifyCost(amount(match == null ? null : match.packaging()), uncanceled, currency, gaps,
                Gap.PACKAGING_COST_MISSING, Gap.PACKAGING_CURRENCY_MISMATCH);
        }
    }

    private static void verifyCost(Money cost, long quantity, CurrencyCode currency, Set<Gap> gaps, Gap missing, Gap mismatch) {
        if (quantity > 0) {
            if (cost == null) {
                gaps.add(missing);
            } else if (cost.currency() != currency) {
                gaps.add(mismatch);
            }
        }
    }

    private static PreparedOrder prepare(OrderSource order, Set<Long> lineIds, Map<Long, Long> claimOrders, boolean skipFullyCanceledCosts) {
        Set<Gap> gaps = EnumSet.noneOf(Gap.class);
        if (order.lines().isEmpty()) {
            gaps.add(Gap.ORDER_LINES_MISSING);
        }
        Map<Long, SaleLine> lines = new HashMap<>();
        for (SaleLine line : order.lines()) {
            if (line.unitPrice().currency() != order.currency() || !lineIds.add(line.lineId())) {
                throw new IllegalArgumentException("스냅숏 라인의 통화 또는 식별자가 올바르지 않습니다");
            }
            lines.put(line.lineId(), line);
        }
        Map<Long, Quantities> refunds = new HashMap<>();
        if (order.refundFacts() == null) {
            gaps.add(Gap.REFUND_FACTS_MISSING);
        } else {
            prepareRefunds(order, lines, refunds, gaps, claimOrders);
        }
        Set<CostKey> costKeys = new LinkedHashSet<>();
        for (SaleLine line : order.lines()) {
            var quantities = refunds.get(line.lineId());
            if (line.skuId() != null && (!skipFullyCanceledCosts || quantities == null || quantities.canceled < line.quantity())) {
                costKeys.add(new CostKey(line.skuId(), order.approvedAt()));
            }
        }
        return new PreparedOrder(order, costKeys, refunds, gaps);
    }

    private static void prepareRefunds(OrderSource order, Map<Long, SaleLine> lines, Map<Long, Quantities> refunds, Set<Gap> gaps,
        Map<Long, Long> claimOrders) {
        var facts = order.refundFacts();
        if (facts.netShippingRevenue().currency() != order.currency() || facts.returnDeductionRevenue().currency() != order.currency()) {
            throw new IllegalArgumentException("배송·차감 수입의 통화가 주문과 다릅니다");
        }
        Map<RefundKey, RefundLine> seen = new HashMap<>();
        Map<Long, RefundKind> kinds = new HashMap<>();
        for (RefundLine refund : facts.lines()) {
            Long owner = claimOrders.putIfAbsent(refund.claimId(), order.orderId());
            if (owner != null && owner != order.orderId()) {
                throw new IllegalArgumentException("확정 환불 클레임이 여러 주문에 있습니다");
            }
            RefundKind kind = kinds.putIfAbsent(refund.claimId(), refund.kind());
            SaleLine line = lines.get(refund.lineId());
            if (refund.currency() != order.currency() || (kind != null && kind != refund.kind()) || (line == null && !lines.isEmpty())) {
                throw new IllegalArgumentException("확정 환불의 통화, 유형 또는 주문 라인이 올바르지 않습니다");
            }
            RefundLine previous = seen.putIfAbsent(new RefundKey(refund.claimId(), refund.lineId()), refund);
            if (previous != null) {
                if (!previous.equals(refund)) {
                    throw new IllegalArgumentException("같은 확정 환불 키에 다른 스냅숏이 있습니다");
                }
                continue;
            }
            if (refund.kind() == RefundKind.RETURN && refund.restockedQuantity() == null) {
                gaps.add(Gap.RETURN_RESTOCK_UNKNOWN);
            }
            Quantities quantities = refunds.computeIfAbsent(refund.lineId(), key -> new Quantities());
            quantities.add(refund);
            if (line != null && Math.addExact(quantities.canceled, quantities.returned) > line.quantity()) {
                throw new IllegalArgumentException("확정 취소·반품 수량이 주문 수량을 초과합니다");
            }
        }
    }

    private static ContributionMarginSourceSnapshot assemble(PreparedOrder input, Map<CostKey, Costs> costs, PaymentFee fee, LoadMode mode) {
        Map<CostKey, Costs> orderCosts = new HashMap<>();
        input.costKeys().forEach(key -> {
            if (costs.containsKey(key)) {
                orderCosts.put(key, costs.get(key));
            }
        });
        OrderSource order = input.order();
        Optional<ContributionMarginOrder> calculation = Optional.empty();
        if (mode == LoadMode.VERIFIED) {
            verifySources(input, orderCosts, fee);
        }
        if (input.gaps().isEmpty()) {
            var lines = order.lines().stream()
                .map(line -> calculationLine(order, line, input.refunds().get(line.lineId()), orderCosts, mode == LoadMode.REPORT)).toList();
            calculation = Optional.of(new ContributionMarginOrder(order.orderId(), order.paymentId(), order.currency(), lines, fee.fee(),
                order.refundFacts().netShippingRevenue(), order.refundFacts().returnDeductionRevenue()));
        }
        return new ContributionMarginSourceSnapshot(order, orderCosts, fee, input.gaps(), calculation);
    }

    private static ContributionMarginOrder.Line calculationLine(OrderSource order, SaleLine line, Quantities refund, Map<CostKey, Costs> costs,
        boolean retainKnownSku) {
        Costs match = findLineCosts(order, line, costs);
        var quantities = refund == null ? new Quantities() : refund;
        Long skuId = match == null && !retainKnownSku ? null : line.skuId();
        return new ContributionMarginOrder.Line(line.lineId(), line.productId(), skuId, line.unitPrice(), line.quantity(),
            quantities.canceled, quantities.returned, quantities.restocked, amount(match == null ? null : match.goods()),
            amount(match == null ? null : match.packaging()));
    }

    private static Costs findLineCosts(OrderSource order, SaleLine line, Map<CostKey, Costs> costs) {
        return line.skuId() == null ? null : costs.get(new CostKey(line.skuId(), order.approvedAt()));
    }

    private static Money amount(Cost cost) {
        return cost == null ? null : cost.amount();
    }

    private static <K, V> Map<K, V> fetchBatches(List<K> keys, Function<List<K>, Map<K, V>> fetch, Runnable checkpoint) {
        Map<K, V> result = new HashMap<>();
        for (int from = 0; from < keys.size(); from += ContributionMarginSourcesPort.BATCH_SIZE) {
            checkpoint.run();
            int to = Math.min(from + ContributionMarginSourcesPort.BATCH_SIZE, keys.size());
            result.putAll(fetch.apply(keys.subList(from, to)));
        }
        return result;
    }

    private enum LoadMode {
        PREPARED, VERIFIED, REPORT
    }

    private record PreparedOrder(OrderSource order, Set<CostKey> costKeys, Map<Long, Quantities> refunds, Set<Gap> gaps) {
    }

    private record RefundKey(long claimId, long lineId) {
    }

    private static final class Quantities {

        private long canceled;
        private long returned;
        private long restocked;
        private long restockUnknown;

        private void add(RefundLine line) {
            if (line.kind() == RefundKind.CANCELLATION) {
                canceled = Math.addExact(canceled, line.quantity());
                return;
            }
            returned = Math.addExact(returned, line.quantity());
            if (line.restockedQuantity() == null) {
                restockUnknown = Math.addExact(restockUnknown, line.quantity());
            } else {
                restocked = Math.addExact(restocked, line.restockedQuantity());
            }
        }
    }
}
