package com.commercefoundry.domainlayer.contributionmargin.application.model;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import java.util.Objects;
import java.util.Set;

/** 결제 승인 목록과 주문 스냅숏의 대조 결과. 보류 사유가 없으면 완결이며, 양쪽 0건도 정확한 일치로 본다. */
public record ContributionMarginCohortComparison(Observation observation, Set<Rejection> rejections) {

    public ContributionMarginCohortComparison {
        Objects.requireNonNull(observation);
        rejections = Set.copyOf(rejections);
    }

    public boolean isComplete() {
        return rejections.isEmpty();
    }

    /** 관측의 식별자와 금액은 싣지 않는다. */
    @Override
    public String toString() {
        return "ContributionMarginCohortComparison[paidOrders=%d, expectedDecisions=%d, rejections=%s]"
            .formatted(observation.paidOrders().size(), observation.expectedDecisions().size(), rejections);
    }

    public enum Rejection {
        APPROVALS_MISMATCH, APPROVALS_UNOBSERVED, ORDER_REJECTION_UNVERIFIED
    }
}
