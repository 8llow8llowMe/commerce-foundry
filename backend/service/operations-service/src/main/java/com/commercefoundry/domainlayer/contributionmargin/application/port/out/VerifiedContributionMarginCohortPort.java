package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportAttempt;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 완료 근거가 있는 승인 집합과 같은 범위의 고정 주문 관측 스냅숏만 제공한다. */
public interface VerifiedContributionMarginCohortPort {

    /**
     * 결제 승인 참조와 주문 스냅숏이 정확히 일치할 때만(양쪽 0건 포함) 반환한다.
     * 같은 작업의 재시도에는 같은 관측 자료를 사용한다. 불일치나 관측 실패는 빈 결과로 대체하지 않는다.
     */
    Cohort load(ContributionMarginReportAttempt attempt, Query query);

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
