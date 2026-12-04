package com.commercefoundry.domainlayer.contributionmargin.domain.model;

import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Line;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.OrderTotal;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.ProductKey;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Reason;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginResult.Totals;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 주문 스냅숏 전체를 입력받는 공헌이익 계산. I/O와 누적 저장 상태가 없다. */
public final class ContributionMarginCalculator {

    public ContributionMarginResult calculate(List<ContributionMarginOrder> orders) {
        Set<Long> orderIds = new HashSet<>();
        Set<Long> paymentIds = new HashSet<>();
        List<OrderTotal> orderTotals = new ArrayList<>();
        Map<ProductKey, Accumulator> products = new HashMap<>();
        Map<CurrencyCode, Accumulator> currencies = new HashMap<>();
        for (var order : orders) {
            if (!orderIds.add(order.orderId()) || !paymentIds.add(order.paymentId())) {
                throw new IllegalArgumentException("주문 또는 승인 결제가 중복되었습니다");
            }
            Totals totals = calculateOrder(order, products);
            orderTotals.add(new OrderTotal(order.orderId(), order.currency(), totals));
            currencies.computeIfAbsent(order.currency(), key -> new Accumulator()).add(totals);
        }
        return new ContributionMarginResult(orderTotals, totalsByKey(products), totalsByKey(currencies));
    }

    private static Totals calculateOrder(ContributionMarginOrder order, Map<ProductKey, Accumulator> products) {
        Set<Reason> feeReasons = EnumSet.noneOf(Reason.class);
        long fee = knownFee(order, feeReasons);
        List<FeeShare> shares = allocateFee(order.lines(), fee);
        long unallocated = shares.isEmpty() ? fee : 0;
        var totals = new Accumulator();
        for (int i = 0; i < order.lines().size(); i++) {
            Line line = order.lines().get(i);
            Set<Reason> reasons = EnumSet.noneOf(Reason.class);
            reasons.addAll(feeReasons);
            long allocated = shares.isEmpty() ? 0 : shares.get(i).amount;
            Totals lineTotals = calculateLine(line, allocated, reasons);
            totals.add(lineTotals);
            Accumulator product = products.computeIfAbsent(new ProductKey(line.productId(), order.currency()), key -> new Accumulator());
            product.add(lineTotals);
            if (unallocated != 0) {
                product.reasons.add(Reason.FEE_NOT_ALLOCATED);
            }
        }
        totals.add(new Totals(0, 0, 0, unallocated, unallocated, order.netShippingRevenue().amount(), order.returnDeductionRevenue().amount(), Set.of()));
        return totals.toTotals();
    }

    private static Totals calculateLine(Line line, long fee, Set<Reason> reasons) {
        long uncanceled = line.quantity() - line.canceled();
        long goodsQuantity = uncanceled - line.restocked();
        if (line.skuId() == null && uncanceled > 0) {
            reasons.add(Reason.SKU_MISSING);
        }
        CurrencyCode currency = line.unitPrice().currency();
        long goods = cost(line.goodsUnitCost(), goodsQuantity, currency, reasons, Reason.GOODS_COST_MISSING, Reason.GOODS_CURRENCY_MISMATCH);
        long packaging = cost(line.packagingUnitCost(), uncanceled, currency, reasons, Reason.PACKAGING_COST_MISSING, Reason.PACKAGING_CURRENCY_MISMATCH);
        long netSales = line.unitPrice().times(uncanceled - line.returned()).amount();
        return new Totals(netSales, goods, packaging, fee, 0, 0, 0, reasons);
    }

    private static long cost(Money unitCost, long quantity, CurrencyCode currency, Set<Reason> reasons, Reason missing, Reason mismatch) {
        if (quantity == 0) {
            return 0;
        }
        if (unitCost == null) {
            reasons.add(missing);
            return 0;
        }
        if (unitCost.currency() != currency) {
            reasons.add(mismatch);
            return 0;
        }
        return unitCost.times(quantity).amount();
    }

    private static long knownFee(ContributionMarginOrder order, Set<Reason> reasons) {
        var fee = order.fee();
        if (fee.status() == FeeStatus.UNAVAILABLE) {
            reasons.add(Reason.FEE_UNAVAILABLE);
            return 0;
        }
        if (fee.status() == FeeStatus.PROVISIONAL) {
            reasons.add(Reason.FEE_PROVISIONAL);
        }
        if (fee.currency() != order.currency()) {
            reasons.add(Reason.FEE_CURRENCY_MISMATCH);
            return 0;
        }
        return fee.amount();
    }

    private static List<FeeShare> allocateFee(List<Line> lines, long fee) {
        Set<Long> lineIds = new HashSet<>();
        List<BigInteger> weights = new ArrayList<>(lines.size());
        BigInteger totalWeight = BigInteger.ZERO;
        for (Line line : lines) {
            if (!lineIds.add(line.lineId())) {
                throw new IllegalArgumentException("주문 라인이 중복되었습니다");
            }
            BigInteger weight = BigInteger.valueOf(line.unitPrice().amount()).multiply(BigInteger.valueOf(line.quantity()));
            weights.add(weight);
            totalWeight = totalWeight.add(weight);
        }
        if (totalWeight.signum() == 0) {
            return List.of();
        }

        BigInteger signedFee = BigInteger.valueOf(fee);
        List<FeeShare> shares = new ArrayList<>(lines.size());
        long remaining = fee;
        for (int i = 0; i < lines.size(); i++) {
            BigInteger[] division = signedFee.multiply(weights.get(i)).divideAndRemainder(totalWeight);
            long amount = division[0].longValueExact();
            shares.add(new FeeShare(lines.get(i).lineId(), division[1].abs(), amount));
            remaining = Math.subtractExact(remaining, amount);
        }
        if (remaining != 0) {
            List<FeeShare> priority = shares.stream()
                .sorted(Comparator.comparing((FeeShare share) -> share.remainder).reversed().thenComparingLong(share -> share.lineId))
                .toList();
            for (int i = 0; i < Math.abs(remaining); i++) {
                priority.get(i).amount += Long.signum(remaining);
            }
        }
        return shares;
    }

    private static <K> Map<K, Totals> totalsByKey(Map<K, Accumulator> accumulators) {
        Map<K, Totals> totals = new HashMap<>();
        accumulators.forEach((key, accumulator) -> totals.put(key, accumulator.toTotals()));
        return totals;
    }

    private static final class FeeShare {

        private final long lineId;
        private final BigInteger remainder;
        private long amount;

        private FeeShare(long lineId, BigInteger remainder, long amount) {
            this.lineId = lineId;
            this.remainder = remainder;
            this.amount = amount;
        }
    }

    private static final class Accumulator {

        private long sales;
        private long goods;
        private long packaging;
        private BigInteger fee = BigInteger.ZERO;
        private BigInteger unallocated = BigInteger.ZERO;
        private long shipping;
        private long deduction;
        private final Set<Reason> reasons = EnumSet.noneOf(Reason.class);

        private void add(Totals totals) {
            sales = Math.addExact(sales, totals.merchandiseNetSales());
            goods = Math.addExact(goods, totals.goodsCost());
            packaging = Math.addExact(packaging, totals.packagingCost());
            fee = fee.add(BigInteger.valueOf(totals.pgFee()));
            unallocated = unallocated.add(BigInteger.valueOf(totals.unallocatedFee()));
            shipping = Math.addExact(shipping, totals.netShippingRevenue());
            deduction = Math.addExact(deduction, totals.returnDeductionRevenue());
            reasons.addAll(totals.reasons());
        }

        private Totals toTotals() {
            var totals = new Totals(sales, goods, packaging, fee.longValueExact(), unallocated.longValueExact(), shipping, deduction, reasons);
            totals.contributionMargin();
            return totals;
        }
    }
}
