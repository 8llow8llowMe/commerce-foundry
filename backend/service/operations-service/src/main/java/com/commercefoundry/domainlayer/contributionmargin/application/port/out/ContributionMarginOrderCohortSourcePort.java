package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import java.time.Instant;
import java.util.List;

/** 단일 주문 DB 관측. 상류 승인 마감이나 확정 제외, Job의 재사용 근거는 포함하지 않는다. */
public interface ContributionMarginOrderCohortSourcePort {

    int MAX_APPROVALS = 100;

    Observation observe(Query query, List<Reference> expectedApprovals);

    record Observation(Query query, Instant readStartedAt, List<ContributionMarginOrderFacts> paidOrders, List<Decision> expectedDecisions) {

        public Observation {
            paidOrders = List.copyOf(paidOrders);
            expectedDecisions = List.copyOf(expectedDecisions);
        }
    }

    record Decision(Reference reference, Status status, Long orderPaymentId, RecordedResult recordedResult,
                    boolean reservationRestorationClaimRecorded, Instant reservationRestoredAt) {
    }

    enum Status {
        APPLIED, REJECTION_RECORDED, REFERENCE_MISMATCH, UNOBSERVED
    }

    enum RecordedResult {
        PAID, REJECTED_ORDER_CANCELED, REJECTED_ORDER_NOT_FOUND, REJECTED_PAYMENT_MISMATCH, REJECTED_STOCK_UNAVAILABLE,
        REJECTED_ALREADY_PAID, REJECTED_PAYMENT_NOT_DONE
    }
}
