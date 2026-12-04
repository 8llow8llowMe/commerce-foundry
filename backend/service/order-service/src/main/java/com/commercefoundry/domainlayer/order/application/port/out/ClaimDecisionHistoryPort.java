package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import java.util.List;

public interface ClaimDecisionHistoryPort {
    void append(Claim claim, Kind kind);

    List<ClaimDecisionHistory> findByClaimId(long claimId);
}
