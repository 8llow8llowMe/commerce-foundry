package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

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
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort.PaymentFee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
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

    private final ContributionMarginSourcesPort sources;

    public List<ContributionMarginSourceSnapshot> load(List<OrderSource> orders) {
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
            var input = prepare(order, lineIds, claimOrders);
            costKeys.addAll(input.costKeys());
            prepared.add(input);
        }

        Map<CostKey, Costs> costs = fetchBatches(List.copyOf(costKeys), sources::findCosts);
        Map<Long, PaymentFee> fees = fetchBatches(List.copyOf(paymentIds), sources::findPaymentFees);
        return prepared.stream().map(input -> assemble(input, costs, fees.get(input.order().paymentId()))).toList();
    }

    private static PreparedOrder prepare(OrderSource order, Set<Long> lineIds, Map<Long, Long> claimOrders) {
        Set<Gap> gaps = EnumSet.noneOf(Gap.class);
        if (order.lines().isEmpty()) {
            gaps.add(Gap.ORDER_LINES_MISSING);
        }
        Map<Long, SaleLine> lines = new HashMap<>();
        Set<CostKey> costKeys = new LinkedHashSet<>();
        for (SaleLine line : order.lines()) {
            if (line.unitPrice().currency() != order.currency() || !lineIds.add(line.lineId())) {
                throw new IllegalArgumentException("스냅숏 라인의 통화 또는 식별자가 올바르지 않습니다");
            }
            lines.put(line.lineId(), line);
            if (line.skuId() != null) {
                costKeys.add(new CostKey(line.skuId(), order.approvedAt()));
            }
        }
        Map<Long, Quantities> refunds = new HashMap<>();
        if (order.refundFacts() == null) {
            gaps.add(Gap.REFUND_FACTS_MISSING);
        } else {
            prepareRefunds(order, lines, refunds, gaps, claimOrders);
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

    private static ContributionMarginSourceSnapshot assemble(PreparedOrder input, Map<CostKey, Costs> costs, PaymentFee fee) {
        Map<CostKey, Costs> orderCosts = new HashMap<>();
        input.costKeys().forEach(key -> {
            if (costs.containsKey(key)) {
                orderCosts.put(key, costs.get(key));
            }
        });
        OrderSource order = input.order();
        Optional<ContributionMarginOrder> calculation = Optional.empty();
        if (input.gaps().isEmpty()) {
            var lines = order.lines().stream().map(line -> calculationLine(order, line, input.refunds().get(line.lineId()), orderCosts)).toList();
            calculation = Optional.of(new ContributionMarginOrder(order.orderId(), order.paymentId(), order.currency(), lines, fee.fee(),
                order.refundFacts().netShippingRevenue(), order.refundFacts().returnDeductionRevenue()));
        }
        return new ContributionMarginSourceSnapshot(order, orderCosts, fee, input.gaps(), calculation);
    }

    private static ContributionMarginOrder.Line calculationLine(OrderSource order, SaleLine line, Quantities refund, Map<CostKey, Costs> costs) {
        Costs match = line.skuId() == null ? null : costs.get(new CostKey(line.skuId(), order.approvedAt()));
        var quantities = refund == null ? new Quantities() : refund;
        return new ContributionMarginOrder.Line(line.lineId(), line.productId(), match == null ? null : line.skuId(), line.unitPrice(), line.quantity(),
            quantities.canceled, quantities.returned, quantities.restocked, amount(match == null ? null : match.goods()),
            amount(match == null ? null : match.packaging()));
    }

    private static Money amount(Cost cost) {
        return cost == null ? null : cost.amount();
    }

    private static <K, V> Map<K, V> fetchBatches(List<K> keys, Function<List<K>, Map<K, V>> fetch) {
        Map<K, V> result = new HashMap<>();
        for (int from = 0; from < keys.size(); from += ContributionMarginSourcesPort.BATCH_SIZE) {
            int to = Math.min(from + ContributionMarginSourcesPort.BATCH_SIZE, keys.size());
            result.putAll(fetch.apply(keys.subList(from, to)));
        }
        return result;
    }

    private record PreparedOrder(OrderSource order, Set<CostKey> costKeys, Map<Long, Quantities> refunds, Set<Gap> gaps) {
    }

    private record RefundKey(long claimId, long lineId) {
    }

    private static final class Quantities {

        private long canceled;
        private long returned;
        private long restocked;

        private void add(RefundLine line) {
            if (line.kind() == RefundKind.CANCELLATION) {
                canceled = Math.addExact(canceled, line.quantity());
                return;
            }
            returned = Math.addExact(returned, line.quantity());
            if (line.restockedQuantity() != null) {
                restocked = Math.addExact(restocked, line.restockedQuantity());
            }
        }
    }
}
