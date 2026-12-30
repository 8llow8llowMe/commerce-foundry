package com.commercefoundry.domainlayer.contributionmargin.application.port.out;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import java.time.Instant;
import java.util.List;

/** 단일 주문 DB 관측. 상류 승인 마감이나 확정 제외, Job의 재사용 근거는 포함하지 않는다. */
public interface ContributionMarginOrderCohortSourcePort {

    int MAX_APPROVALS = 1_000;

    Observation observe(Query query, List<Reference> expectedApprovals);

    record Observation(Query query, Instant readStartedAt, List<ContributionMarginOrderFacts> paidOrders, List<Decision> expectedDecisions) {

        public Observation {
            paidOrders = List.copyOf(paidOrders);
            expectedDecisions = List.copyOf(expectedDecisions);
        }
    }

    record Decision(Reference reference, Status status, Long orderPaymentId, RecordedResult recordedResult,
                    boolean reservationRestorationClaimRecorded, Instant reservationRestoredAt) {

        /** 같은 결제 ID로 읽은 PAID 자료와 승인별 원장 판정이 양립하는지 검사한다. */
        public boolean isConsistentWith(Reference paid) {
            if (reference == null || status == null || (orderPaymentId != null && orderPaymentId <= 0)) {
                return false;
            }
            boolean exactPaid = reference.equals(paid);
            boolean claim = reservationRestorationClaimRecorded;
            boolean hasEvidence = orderPaymentId != null || recordedResult != null || claim || reservationRestoredAt != null;
            return switch (status) {
                case APPLIED -> exactPaid && orderPaymentId != null && recordedResult == RecordedResult.PAID && !claim && reservationRestoredAt == null;
                case REJECTION_RECORDED -> paid == null && orderPaymentId != null && recordedResult != null && recordedResult != RecordedResult.PAID
                    && (!claim || recordedResult == RecordedResult.REJECTED_ORDER_CANCELED || recordedResult == RecordedResult.REJECTED_PAYMENT_NOT_DONE)
                    && (reservationRestoredAt == null || claim);
                case REFERENCE_MISMATCH -> !exactPaid && !hasEvidence;
                case UNOBSERVED -> paid == null && !hasEvidence;
            };
        }
    }

    enum Status {
        APPLIED, REJECTION_RECORDED, REFERENCE_MISMATCH, UNOBSERVED
    }

    enum RecordedResult {
        PAID, REJECTED_ORDER_CANCELED, REJECTED_ORDER_NOT_FOUND, REJECTED_PAYMENT_MISMATCH, REJECTED_STOCK_UNAVAILABLE,
        REJECTED_ALREADY_PAID, REJECTED_PAYMENT_NOT_DONE
    }
}
