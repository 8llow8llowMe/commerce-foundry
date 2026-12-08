package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Approval;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Cohort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginOrderCohortProcessor {

    private final ContributionMarginOrderObservationReader observations;
    private final ContributionMarginSnapshotProcessor snapshots;

    /** 검증된 승인 집합과 관측한 주문이 정확히 일치할 때만 리포트 비용 조회로 넘어간다. */
    public List<ContributionMarginOrder> loadForReport(Query query, Cohort cohort, Runnable checkpoint) {
        if (cohort == null || !cohort.query().equals(query) || cohort.orders().size() != cohort.includedApprovals().size()) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
        Set<Approval> observed = new HashSet<>();
        for (ContributionMarginOrderFacts order : cohort.orders()) {
            if (!query.contains(order.approvedAt()) || (query.currency() != null && order.currency() != query.currency())
                || !observed.add(Approval.of(order))) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }
        }
        if (!observed.equals(cohort.includedApprovals())) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
        return snapshots.loadForReport(cohort.orders(), checkpoint);
    }

    /** 검증된 마지막 페이지까지 모은 후 원가·수수료를 읽는다. */
    public List<ContributionMarginSourceSnapshot> load(Query query) {
        var orders = observations.read(query, Integer.MAX_VALUE);

        try {
            return snapshots.loadVerified(orders);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
    }
}
