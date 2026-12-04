package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
import java.util.Optional;

public interface ManualNoRefundEvidenceStore {
    Optional<ManualNoRefundEvidence> find(long claimId);
    void insert(ManualNoRefundEvidence evidence);
}
