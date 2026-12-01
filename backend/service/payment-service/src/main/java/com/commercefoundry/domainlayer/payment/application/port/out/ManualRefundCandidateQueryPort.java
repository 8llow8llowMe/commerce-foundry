package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.application.port.out.query.ManualRefundCandidateQueryResult;
import java.util.List;

public interface ManualRefundCandidateQueryPort {

    long findUpperClaimId();

    List<ManualRefundCandidateQueryResult> findCandidates(long afterClaimId, long upperClaimId, int limit);
}
