package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class ContributionMarginCohortObservationProcessorTest {

    private static final Query QUERY = new Query(Instant.parse("2026-12-01T00:00:00Z"), Instant.parse("2026-12-02T00:00:00Z"), CurrencyCode.KRW);
    private static final Reference APPROVAL = new Reference(1, 101, QUERY.from(), CurrencyCode.KRW);

    private final ContributionMarginPaymentApprovalSourcePort payments = mock(ContributionMarginPaymentApprovalSourcePort.class);
    private final ContributionMarginOrderCohortSourcePort orders = mock(ContributionMarginOrderCohortSourcePort.class);
    private final ContributionMarginCohortObservationProcessor processor = new ContributionMarginCohortObservationProcessor(payments, orders);

    @Test
    void rejectsMissingAndRepeatedPaymentEvidenceBeforeDoingAnyOrderRead() {
        when(payments.findApprovals(QUERY)).thenReturn(null, List.of(APPROVAL, APPROVAL));
        assertFailure(Kind.REJECTED);
        assertFailure(Kind.REJECTED);
        verifyNoInteractions(orders);
    }

    @Test
    void rejectsTheFirstApprovalBeyondTheBudgetWithoutTruncatingIt() {
        var tooMany = LongStream.rangeClosed(1, 101).mapToObj(id -> new Reference(id, 1000 + id, QUERY.from(), CurrencyCode.KRW)).toList();
        when(payments.findApprovals(QUERY)).thenReturn(tooMany);
        assertFailure(Kind.OUT_OF_BOUNDS);
        verifyNoInteractions(orders);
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
        var paid = new ContributionMarginOrderFacts(1, 101, QUERY.from(), CurrencyCode.KRW, Money.of(100, CurrencyCode.KRW),
            Money.zero(CurrencyCode.KRW), Money.of(100, CurrencyCode.KRW), List.of(), List.of());
        var incomplete = new Decision(APPROVAL, Status.APPLIED, null, null, false, null);
        when(orders.observe(QUERY, List.of(APPROVAL))).thenReturn(new Observation(QUERY, QUERY.to(), List.of(paid), List.of(incomplete)));
        assertFailure(Kind.REJECTED);
    }

    private void assertFailure(Kind kind) {
        assertThatThrownBy(() -> processor.compare(QUERY)).isInstanceOfSatisfying(ContributionMarginSourceFailure.class,
            failure -> assertThat(failure.kind()).isEqualTo(kind));
    }
}
