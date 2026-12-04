package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client;

import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.PaymentFeeSnapshotClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.feign.SkuCostSnapshotClient;
import com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support.ContributionMarginSourceInternalResponseSupport;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginSourcesPort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.FeeStatus;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
@RequiredArgsConstructor
public class ContributionMarginSourceClientAdapter implements ContributionMarginSourcesPort {

    private static final Fee UNAVAILABLE = new Fee(FeeStatus.UNAVAILABLE, null, null);

    private final SkuCostSnapshotClient skuCostClient;
    private final PaymentFeeSnapshotClient paymentFeeClient;
    private final ContributionMarginSourceInternalResponseSupport support;

    @Override
    public Map<CostKey, Costs> findCosts(List<CostKey> keys) {
        var query = new SkuCostSnapshotClient.Query(keys.stream().map(key -> new SkuCostSnapshotClient.Point(key.skuId(), key.at())).toList());
        var snapshot = support.body("product-service", () -> skuCostClient.query(query));
        try {
            Set<CostKey> expected = Set.copyOf(keys);
            Map<CostKey, Costs> rows = new HashMap<>();
            for (var row : snapshot.items()) {
                var key = new CostKey(parseId(row.skuId()), row.at());
                if (!expected.contains(key) || !key.at().equals(row.at())) {
                    throw rejected();
                }
                if (rows.putIfAbsent(key, costsAt(row, key)) != null) {
                    throw rejected();
                }
            }
            return Map.copyOf(rows);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw rejected();
        }
    }

    private static Costs costsAt(SkuCostSnapshotClient.Row row, CostKey key) {
        Map<CostType, Cost> byType = new EnumMap<>(CostType.class);
        for (var item : row.costs()) {
            CostType type = CostType.valueOf(item.costType().code());
            if (item.effectiveFrom().isAfter(key.at())) {
                throw rejected();
            }
            var amount = item.amount();
            var cost = new Cost(Money.of(minorUnits(amount.amount()), CurrencyCode.valueOf(amount.currency())), item.effectiveFrom(), item.recordedAt());
            if (byType.putIfAbsent(type, cost) != null) {
                throw rejected();
            }
        }
        return new Costs(byType.get(CostType.GOODS), byType.get(CostType.PACKAGING));
    }

    @Override
    public Map<Long, PaymentFee> findPaymentFees(List<Long> paymentIds) {
        var snapshot = support.body("payment-service", () -> paymentFeeClient.getFees(paymentIds));
        try {
            boolean enabled = Objects.requireNonNull(snapshot.settlementEnabled());
            if (!enabled && !snapshot.items().isEmpty()) {
                throw rejected();
            }
            Set<Long> expected = Set.copyOf(paymentIds);
            Map<Long, PaymentFee> rows = new HashMap<>();
            for (var item : snapshot.items()) {
                long paymentId = parseId(item.paymentId());
                if (!expected.contains(paymentId) || rows.putIfAbsent(paymentId, toPaymentFee(item)) != null) {
                    throw rejected();
                }
            }
            FeeAvailability missing = enabled ? FeeAvailability.PAYMENT_OMITTED : FeeAvailability.SETTLEMENT_DISABLED;
            paymentIds.forEach(id -> rows.putIfAbsent(id, new PaymentFee(missing, UNAVAILABLE)));
            return Map.copyOf(rows);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw rejected();
        }
    }

    private static PaymentFee toPaymentFee(PaymentFeeSnapshotClient.Item item) {
        FeeStatus status = FeeStatus.valueOf(item.feeStatus().code());
        var amount = item.feeAmount();
        Fee fee = amount == null ? new Fee(status, null, null) : new Fee(status, minorUnits(amount.amount()), CurrencyCode.valueOf(amount.currency()));
        return new PaymentFee(FeeAvailability.PROVIDED, fee);
    }

    private static long minorUnits(JsonNode amount) {
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong()) {
            throw rejected();
        }
        return amount.longValue();
    }

    private static long parseId(String value) {
        long id = Long.parseLong(value);
        if (id <= 0 || !Long.toString(id).equals(value)) {
            throw rejected();
        }
        return id;
    }

    private static ContributionMarginSourceFailure rejected() {
        return new ContributionMarginSourceFailure(Kind.REJECTED);
    }

    private enum CostType {
        GOODS, PACKAGING
    }
}
