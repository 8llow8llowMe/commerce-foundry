package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginCohortComparison.Rejection;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Decision;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Observation;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.RecordedResult;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderCohortSourcePort.Status;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginPaymentApprovalSourcePort.Reference;
import com.commercefoundry.shared.commerce.CurrencyCode;
import com.commercefoundry.shared.commerce.Money;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ContributionMarginCohortObservationProcessorTest {

    private static final Query QUERY = new Query(Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-02T00:00:00Z"), CurrencyCode.KRW);
    private static final Reference APPROVAL = new Reference(1, 101, QUERY.from(), CurrencyCode.KRW);

    private final ContributionMarginPaymentApprovalSourcePort payments = mock(ContributionMarginPaymentApprovalSourcePort.class);
    private final ContributionMarginOrderCohortSourcePort orders = mock(ContributionMarginOrderCohortSourcePort.class);
    private final ContributionMarginCohortObservationProcessor processor = new ContributionMarginCohortObservationProcessor(payments, orders);

    @Test
    void completesAnExactMatchAndReturnsTheObservationThatProvedIt() {
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL));
        var applied = new Decision(APPROVAL, Status.APPLIED, 9L, RecordedResult.PAID, false, null);
        var observation = new Observation(QUERY, QUERY.to(), List.of(paid(APPROVAL)), List.of(applied));
        when(orders.observe(QUERY, List.of(APPROVAL))).thenReturn(observation);

        var comparison = processor.observe(QUERY);

        assertThat(comparison.isComplete()).isTrue();
        assertThat(comparison).isEqualTo(new ContributionMarginCohortComparison(observation, Set.of()));
    }

    @Test
    void completesWhenBothSourcesAreEmpty() {
        when(payments.findApprovals(QUERY)).thenReturn(List.of());
        when(orders.observe(QUERY, List.of())).thenReturn(new Observation(QUERY, QUERY.to(), List.of(), List.of()));

        assertThat(processor.observe(QUERY).isComplete()).isTrue();
    }

    @Test
    void holdsEveryDifferenceInsteadOfCompletingTheMatchedPart() {
        var missing = new Reference(2, 102, QUERY.from(), CurrencyCode.KRW);
        var rejected = new Reference(3, 103, QUERY.from(), CurrencyCode.KRW);
        var extra = new Reference(4, 104, QUERY.from(), CurrencyCode.KRW);
        var expected = List.of(APPROVAL, missing, rejected);
        when(payments.findApprovals(QUERY)).thenReturn(expected);
        when(orders.observe(QUERY, expected)).thenReturn(new Observation(QUERY, QUERY.to(), List.of(paid(APPROVAL), paid(extra)), List.of(
            new Decision(APPROVAL, Status.APPLIED, 9L, RecordedResult.PAID, false, null),
            new Decision(missing, Status.UNOBSERVED, null, null, false, null),
            new Decision(rejected, Status.REJECTION_RECORDED, 10L, RecordedResult.REJECTED_ORDER_CANCELED, true, QUERY.to()))));

        var comparison = processor.observe(QUERY);

        assertThat(comparison.isComplete()).isFalse();
        assertThat(comparison.rejections()).containsExactlyInAnyOrder(Rejection.APPROVALS_MISMATCH, Rejection.APPROVALS_UNOBSERVED,
            Rejection.ORDER_REJECTION_UNVERIFIED);
    }

    @Test
    void rejectsMissingAndRepeatedPaymentEvidenceBeforeDoingAnyOrderRead() {
        when(payments.findApprovals(QUERY)).thenReturn(null, List.of(APPROVAL, APPROVAL));
        assertFailure(Kind.REJECTED);
        assertFailure(Kind.REJECTED);
        verifyNoInteractions(orders);
    }

    @Test
    void rejectsTheFirstApprovalBeyondTheBudgetWithoutTruncatingIt() {
        var tooMany = LongStream.rangeClosed(1, 1_001).mapToObj(id -> new Reference(id, 10_000 + id, QUERY.from(), CurrencyCode.KRW)).toList();
        when(payments.findApprovals(QUERY)).thenReturn(tooMany);
        assertFailure(Kind.OUT_OF_BOUNDS);
        verifyNoInteractions(orders);
    }

    /** 주문 스냅숏에 이미 반영된 새 승인은 1차 목록에 없어 추가 PAID 로도 보인다. 종결 거절이 아니라 다시 읽으면 풀리는 상태다. */
    @Test
    void retriesBeforeComparingWhenAnApprovalAppearsBetweenTheTwoPaymentReads() {
        var late = new Reference(2, 102, QUERY.from(), CurrencyCode.KRW);
        var applied = new Decision(APPROVAL, Status.APPLIED, 9L, RecordedResult.PAID, false, null);
        when(orders.observe(QUERY, List.of(APPROVAL)))
            .thenReturn(new Observation(QUERY, QUERY.to(), List.of(paid(APPROVAL), paid(late)), List.of(applied)));

        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL), List.of(APPROVAL, late));
        assertFailure(Kind.UNAVAILABLE);
        // 건수가 같아도 구성이 다르면 같은 집합이 아니다.
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL), List.of(late));
        assertFailure(Kind.UNAVAILABLE);

        // 결제 집합이 그대로인데 주문에만 있는 승인은 원천의 어긋남이다.
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL));
        assertThat(processor.observe(QUERY).rejections()).containsExactly(Rejection.APPROVALS_MISMATCH);
    }

    @Test
    void rejectsAMissingSecondPaymentRead() {
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL)).thenReturn(null);
        var applied = new Decision(APPROVAL, Status.APPLIED, 9L, RecordedResult.PAID, false, null);
        when(orders.observe(QUERY, List.of(APPROVAL))).thenReturn(new Observation(QUERY, QUERY.to(), List.of(paid(APPROVAL)), List.of(applied)));
        assertFailure(Kind.REJECTED);
    }

    @Test
    void failsClosedWhenAnOrderSourceClaimsAppliedWithoutThePaidRow() {
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL));
        var applied = new Decision(APPROVAL, Status.APPLIED, 9L, RecordedResult.PAID, false, null);
        when(orders.observe(QUERY, List.of(APPROVAL))).thenReturn(null, new Observation(QUERY, QUERY.to(), List.of(), List.of(applied)));
        assertFailure(Kind.REJECTED);
        assertFailure(Kind.REJECTED);
    }

    @Test
    void failsClosedWhenAnAppliedDecisionLacksItsOrderLedgerEvidence() {
        when(payments.findApprovals(QUERY)).thenReturn(List.of(APPROVAL));
        var incomplete = new Decision(APPROVAL, Status.APPLIED, null, null, false, null);
        when(orders.observe(QUERY, List.of(APPROVAL))).thenReturn(new Observation(QUERY, QUERY.to(), List.of(paid(APPROVAL)), List.of(incomplete)));
        assertFailure(Kind.REJECTED);
    }

    private static ContributionMarginOrderFacts paid(Reference approval) {
        return new ContributionMarginOrderFacts(approval.orderId(), approval.paymentId(), approval.approvedAt(), CurrencyCode.KRW,
            Money.of(100, CurrencyCode.KRW), Money.zero(CurrencyCode.KRW), Money.of(100, CurrencyCode.KRW), List.of(), List.of());
    }

    private void assertFailure(Kind kind) {
        assertThatThrownBy(() -> processor.observe(QUERY)).isInstanceOfSatisfying(ContributionMarginSourceFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(kind));
    }
}
