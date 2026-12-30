package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.outOfBounds;
import static com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.rejected;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison.Rejection;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ContributionMarginCohortObservationProcessor {

    private final ContributionMarginPaymentApprovalSourcePort approvals;
    private final ContributionMarginOrderCohortSourcePort orders;

    /**
     * 결제 승인 참조 전체를 주문 관측 앞뒤로 두 번 읽고 주문 DB의 한 스냅숏과 대조한다. 승인 집합은 추가만 되고 키가 바뀌지 않아
     * 두 번이 같으면 그 사이 주문 스냅숏 시점의 결제 집합과도 같다. 스냅숏 뒤에 확정된 승인과 기록된 환불은 새 리포트가 반영한다.
     */
    public ContributionMarginCohortComparison observe(Query query) {
        if (query == null) {
            throw rejected();
        }
        var expected = findApprovals(query);
        checkBounds(expected.size());
        var paymentById = new HashMap<Long, Reference>();
        var paymentOrderIds = new HashSet<Long>();
        for (Reference reference : expected) {
            addReference(query, reference, paymentById, paymentOrderIds);
        }

        // 빈 승인 목록도 주문의 독립 PAID 관측과 대조한다.
        expected = List.copyOf(expected);
        var observation = orders.observe(query, expected);
        // 주문 대조보다 먼저 본다. 읽는 동안 늘어난 승인은 주문 자료의 어긋남이 아니라 다시 읽으면 풀리는 상태다.
        var confirmed = findApprovals(query);
        if (!expected.equals(confirmed)) {
            log.warn("공헌이익 원천을 읽는 동안 결제 승인 집합이 바뀌었습니다. 1차={}건, 2차={}건", expected.size(), confirmed.size());
            throw new ContributionMarginSourceFailure(Kind.UNAVAILABLE);
        }
        return new ContributionMarginCohortComparison(observation, compareObservation(query, expected, paymentById, observation));
    }

    private List<Reference> findApprovals(Query query) {
        var references = approvals.findApprovals(query);
        if (references == null) {
            throw rejected();
        }
        return references;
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
