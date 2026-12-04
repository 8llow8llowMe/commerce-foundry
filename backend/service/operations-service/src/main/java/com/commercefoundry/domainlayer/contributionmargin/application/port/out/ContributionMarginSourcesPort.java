package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder.Fee;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public interface ContributionMarginSourcesPort {

    int BATCH_SIZE = 100;

    /** 응답에 없는 SKU는 키가 없다. 빈 Costs는 SKU는 있으나 원가 미입력이다. */
    Map<CostKey, Costs> findCosts(List<CostKey> keys);

    /** 요청한 결제마다 제공 여부와 수수료 상태를 반환한다. */
    Map<Long, PaymentFee> findPaymentFees(List<Long> paymentIds);

    record CostKey(long skuId, Instant at) {

        private static final Instant MAX_AT = Instant.parse("9999-12-31T23:59:59.999999Z");

        public CostKey {
            Objects.requireNonNull(at, "at");
            if (skuId <= 0 || at.isBefore(Instant.EPOCH) || at.isAfter(MAX_AT)) {
                throw new IllegalArgumentException("원가 조회 키가 올바르지 않습니다");
            }
            at = at.truncatedTo(ChronoUnit.MICROS);
        }
    }

    record Cost(Money amount, Instant effectiveFrom, Instant recordedAt) {

        public Cost {
            Objects.requireNonNull(amount, "amount");
            Objects.requireNonNull(effectiveFrom, "effectiveFrom");
            Objects.requireNonNull(recordedAt, "recordedAt");
        }
    }

    record Costs(Cost goods, Cost packaging) {
    }

    enum FeeAvailability {
        PROVIDED, PAYMENT_OMITTED, SETTLEMENT_DISABLED
    }

    record PaymentFee(FeeAvailability availability, Fee fee) {

        public PaymentFee {
            Objects.requireNonNull(availability, "availability");
            Objects.requireNonNull(fee, "fee");
        }
    }
}
