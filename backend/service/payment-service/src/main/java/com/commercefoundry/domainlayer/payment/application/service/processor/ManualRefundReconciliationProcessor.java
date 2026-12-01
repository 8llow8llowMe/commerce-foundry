package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.info.ManualRefundReconciliationInfo;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualRefundCandidateQueryPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ManualRefundReconciliationProcessor {

    private final ManualRefundCandidateQueryPort queryPort;

    @Transactional(readOnly = true, timeout = 2)
    public ManualRefundReconciliationInfo candidates(long afterClaimId, Long upperClaimId, int size) {
        long upper = upperClaimId == null ? queryPort.findUpperClaimId() : upperClaimId;
        if (afterClaimId == upper) {
            return new ManualRefundReconciliationInfo(upper, List.of(), null);
        }

        var rows = queryPort.findCandidates(afterClaimId, upper, size + 1);
        var items = rows.stream()
            .limit(size)
            .map(row -> new ManualRefundReconciliationInfo.Candidate(row.claimId(), row.paymentId(), row.status()))
            .toList();
        Long nextAfterClaimId = rows.size() > size ? items.getLast().claimId() : null;
        return new ManualRefundReconciliationInfo(upper, items, nextAfterClaimId);
    }
}
