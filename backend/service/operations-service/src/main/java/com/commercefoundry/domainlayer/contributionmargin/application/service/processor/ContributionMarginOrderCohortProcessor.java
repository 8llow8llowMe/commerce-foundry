package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceSnapshot;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Cursor;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Approval;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.VerifiedContributionMarginCohortPort.Cohort;
import com.commercefoundry.domainlayer.contributionmargin.domain.model.ContributionMarginOrder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ContributionMarginOrderCohortProcessor {

    private final ContributionMarginOrderSourcePort orderSource;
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
        List<ContributionMarginOrderFacts> orders = new ArrayList<>();
        Set<Long> orderIds = new HashSet<>();
        Set<Long> paymentIds = new HashSet<>();
        Set<Long> cursorIds = new HashSet<>();
        Cursor after = null;
        do {
            var page = orderSource.findOrders(query, after);
            var rows = page.orders();
            int size = rows.size();
            var next = page.next();
            if (size > ContributionMarginOrderSourcePort.PAGE_SIZE || (after != null && size == 0)
                || (next != null && size != ContributionMarginOrderSourcePort.PAGE_SIZE)) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }

            Instant lastApprovedAt = after == null ? query.from() : after.approvedAt();
            int rowsAtPreviousCursorTime = 0;
            int rowsAtLastApprovedTime = 0;
            for (var order : rows) {
                Instant approvedAt = order.approvedAt();
                if (!query.contains(approvedAt) || approvedAt.isBefore(lastApprovedAt)
                    || (query.currency() != null && order.currency() != query.currency())
                    || !orderIds.add(order.orderId()) || !paymentIds.add(order.paymentId())) {
                    throw new ContributionMarginSourceFailure(Kind.REJECTED);
                }
                if (after != null && approvedAt.equals(after.approvedAt())) {
                    rowsAtPreviousCursorTime++;
                }
                rowsAtLastApprovedTime = approvedAt.equals(lastApprovedAt) ? rowsAtLastApprovedTime + 1 : 1;
                lastApprovedAt = approvedAt;
            }

            if (after != null && Long.MAX_VALUE - after.approvalId() < rowsAtPreviousCursorTime) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }
            // 두 커서 시각이 같으면 이번 페이지의 승인 반영 ID가 모두 (after, next]에 들어가야 한다.
            if (next != null && (!next.approvedAt().equals(lastApprovedAt) || next.approvalId() < rowsAtLastApprovedTime
                || (after != null && !next.canFollow(after, size)) || !cursorIds.add(next.approvalId()))) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }
            orders.addAll(rows);
            after = next;
        } while (after != null);

        try {
            return snapshots.loadVerified(orders);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
    }
}
