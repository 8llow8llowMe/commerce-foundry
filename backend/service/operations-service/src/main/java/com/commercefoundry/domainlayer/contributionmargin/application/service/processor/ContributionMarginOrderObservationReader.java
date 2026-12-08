package com.commercefoundry.domainlayer.contributionmargin.application.service.processor;

import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginOrderFacts;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Cursor;
import com.commercefoundry.domainlayer.contributionmargin.application.port.out.ContributionMarginOrderSourcePort.Query;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ContributionMarginOrderObservationReader {

    private final ContributionMarginOrderSourcePort orderSource;

    /** 페이지를 모아도 각 페이지의 관측 시점은 고정되지 않는다. */
    List<ContributionMarginOrderFacts> read(Query query, int maxOrders) {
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
            int remaining = maxOrders - orders.size();
            if (size > remaining || (next != null && size == remaining)) {
                throw new ContributionMarginSourceFailure(Kind.REJECTED);
            }
            orders.addAll(rows);
            after = next;
        } while (after != null);


        return orders;
    }
}
