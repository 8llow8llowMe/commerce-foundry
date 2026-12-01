package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentCancelRepository;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualRefundCandidateQueryPort;
import com.commercefoundry.domainlayer.payment.application.port.out.query.ManualRefundCandidateQueryResult;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentCancel.Status;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundCandidateQueryAdapter implements ManualRefundCandidateQueryPort {

    private static final List<Status> MANUAL_REFUND_STATUSES = List.of(Status.EXTERNAL_PG_REFUNDED, Status.OFF_PG_REFUNDED);

    private final PaymentCancelRepository repository;

    @Override
    public long findUpperClaimId() {
        Long upperClaimId = repository.findManualRefundUpperClaimId(MANUAL_REFUND_STATUSES);
        return upperClaimId == null ? 0 : upperClaimId;
    }

    @Override
    public List<ManualRefundCandidateQueryResult> findCandidates(long afterClaimId, long upperClaimId, int limit) {
        return repository.findManualRefundCandidates(MANUAL_REFUND_STATUSES, afterClaimId, upperClaimId, Limit.of(limit));
    }
}
