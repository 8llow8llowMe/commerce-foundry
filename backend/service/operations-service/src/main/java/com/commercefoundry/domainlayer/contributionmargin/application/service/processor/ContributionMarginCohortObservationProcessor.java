package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.outOfBounds;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison.Rejection;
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

    /**
     * 결제 승인 참조를 먼저 읽고 주문 DB의 한 스냅숏과 대조한다. 참조를 읽은 뒤 확정돼 스냅숏까지 주문에 반영되지 않은 승인과
     * 스냅숏까지 기록되지 않은 환불은 완결된 관측에도 없으며 새 리포트가 반영한다.
     */
    public ContributionMarginCohortComparison observe(Query query) {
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
        return new ContributionMarginCohortComparison(observation, compareObservation(query, expected, paymentById, observation));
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
                    // 같은 스냅숏의 PAID 주문과 참조 전체가 일치한다.
                }
                case REFERENCE_MISMATCH -> rejections.add(Rejection.APPROVALS_MISMATCH);
                case UNOBSERVED -> rejections.add(Rejection.APPROVALS_UNOBSERVED);
                case REJECTION_RECORDED -> rejections.add(Rejection.ORDER_REJECTION_UNVERIFIED);
            }
        }
        return rejections;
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
            throw outOfBounds();
        }
    }
}
