package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 완료 근거가 있는 승인 집합과 같은 범위의 고정 주문 관측 스냅숏만 제공한다. */
public interface VerifiedContributionMarginCohortPort {

    /**
     * 결제 소유 기대 승인마다 주문 반영 또는 근거 있는 확정 제외를 검증한 뒤 반환한다.
     * 같은 작업의 재시도에는 같은 관측 자료를 사용한다. 미해결 승인이나 관측 실패는 빈 결과로 대체하지 않는다.
     */
    Cohort load(long jobId, Query query);

    record Cohort(Query query, Set<Approval> includedApprovals, List<ContributionMarginOrderFacts> orders) {

        public Cohort {
            Objects.requireNonNull(query);
            includedApprovals = Set.copyOf(includedApprovals);
            orders = List.copyOf(orders);
        }
    }

    record Approval(long orderId, long paymentId, Instant approvedAt, CurrencyCode currency) {

        public static Approval of(ContributionMarginOrderFacts order) {
            return new Approval(order.orderId(), order.paymentId(), order.approvedAt(), order.currency());
        }
    }
}
