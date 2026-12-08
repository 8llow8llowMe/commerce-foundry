package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import java.util.HashSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginCohortObservationProcessor {

    private final ContributionMarginPaymentApprovalSourcePort approvals;
    private final ContributionMarginOrderObservationReader orders;

    /** 현재 원천으로 판별할 수 있는 거절 사유. 작업에 전달할 검증 코호트는 만들 수 없다. */
    public Rejection compare(Query query) {
        var paymentReferences = new HashSet<>(approvals.findApprovals(query));
        var observed = new HashSet<Reference>();
        for (var order : orders.read(query, ContributionMarginPaymentApprovalSourcePort.MAX_REFERENCES)) {
            observed.add(new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency()));
        }
        if (!observed.equals(paymentReferences)) {
            return Rejection.APPROVALS_MISMATCH;
        }
        // 식별자 집합 일치는 마감, 동일 관측 시점, 확정 제외, 작업 재시도 고정의 근거가 아니다.
        return Rejection.SNAPSHOT_UNVERIFIED;
    }

    public enum Rejection {
        APPROVALS_MISMATCH, SNAPSHOT_UNVERIFIED
    }
}
