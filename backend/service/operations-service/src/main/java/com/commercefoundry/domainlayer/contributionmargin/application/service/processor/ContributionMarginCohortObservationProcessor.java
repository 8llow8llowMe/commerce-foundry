package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginCohortObservationProcessor {

    private final ContributionMarginPaymentApprovalSourcePort approvals;
    private final ContributionMarginOrderCohortSourcePort orders;

    /** 보류 사유만 반환한다. 현재 두 원천은 운영 계산이나 확정 금액에 필요한 근거를 제공하지 않는다. */
    public Set<Rejection> compare(Query query) {
        if (query == null) {
            throw rejected();
        }
        var expected = approvals.findApprovals(query);
        if (expected == null) {
            throw rejected();
        }
        checkBounds(expected.size());
        var paymentById = new HashMap<Long, Reference>();
        var paymentOrderIds = new HashSet<Long>();
        for (Reference reference : expected) {
            addReference(query, reference, paymentById, paymentOrderIds);
        }

        // 빈 승인 목록도 주문의 독립 PAID 관측과 대조한다.
        expected = List.copyOf(expected);
        var observation = orders.observe(query, expected);
        return compareObservation(query, expected, paymentById, observation);
    }

    private static Set<Rejection> compareObservation(Query query, List<Reference> expected, Map<Long, Reference> paymentById, Observation observation) {
        if (observation == null || !query.equals(observation.query()) || observation.readStartedAt() == null
            || observation.readStartedAt().isBefore(query.to())) {
            throw rejected();
        }
        checkBounds(observation.paidOrders().size());
        checkBounds(observation.expectedDecisions().size());
        if (observation.expectedDecisions().size() != expected.size()) {
            throw rejected();
        }

        var paidById = new HashMap<Long, Reference>();
        var paidOrderIds = new HashSet<Long>();
        var rejections = EnumSet.noneOf(Rejection.class);
        for (var order : observation.paidOrders()) {
            var reference = new Reference(order.orderId(), order.paymentId(), order.approvedAt(), order.currency());
            addReference(query, reference, paidById, paidOrderIds);
            if (!paymentById.containsKey(reference.paymentId())) {
                rejections.add(Rejection.APPROVALS_MISMATCH);
            }
        }
        for (int index = 0; index < expected.size(); index++) {
            var reference = expected.get(index);
            var decision = observation.expectedDecisions().get(index);
            if (!reference.equals(decision.reference()) || !decision.isConsistentWith(paidById.get(reference.paymentId()))) {
                throw rejected();
            }
            switch (decision.status()) {
                case APPLIED -> {
                    // PAID와 판정이 일치해도 승인 마감은 여전히 확인되지 않았다.
                }
                case REFERENCE_MISMATCH -> rejections.add(Rejection.APPROVALS_MISMATCH);
                case UNOBSERVED -> rejections.add(Rejection.APPROVALS_UNOBSERVED);
                case REJECTION_RECORDED -> rejections.add(Rejection.ORDER_REJECTION_UNVERIFIED);
            }
        }
        if (!rejections.isEmpty()) {
            return Set.copyOf(rejections);
        }
        return Set.of(expected.isEmpty() ? Rejection.EMPTY_OBSERVATION_UNVERIFIED : Rejection.SNAPSHOT_UNVERIFIED);
    }

    private static void addReference(Query query, Reference reference, Map<Long, Reference> byPaymentId, Set<Long> orderIds) {
        if (reference == null || reference.orderId() <= 0 || reference.paymentId() <= 0 || reference.currency() == null
            || !query.contains(reference.approvedAt()) || (query.currency() != null && reference.currency() != query.currency())
            || !orderIds.add(reference.orderId()) || byPaymentId.putIfAbsent(reference.paymentId(), reference) != null) {
            throw rejected();
        }
    }

    private static void checkBounds(int size) {
        if (size > ContributionMarginOrderCohortSourcePort.MAX_APPROVALS) {
            throw new ContributionMarginSourceFailure(Kind.OUT_OF_BOUNDS);
        }
    }

    private static ContributionMarginSourceFailure rejected() {
        return new ContributionMarginSourceFailure(Kind.REJECTED);
    }

    public enum Rejection {
        APPROVALS_MISMATCH, APPROVALS_UNOBSERVED, ORDER_REJECTION_UNVERIFIED, EMPTY_OBSERVATION_UNVERIFIED, SNAPSHOT_UNVERIFIED
    }
}
