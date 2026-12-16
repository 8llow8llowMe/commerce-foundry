package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import java.util.List;

public interface ClaimDecisionHistoryPort {
    /**
     * 결정 이력 1행을 넣고 바로 flush 한다 — 호출 Processor 의 트랜잭션을 필수로 요구한다. DB 제약 위반(예: 운영 DDL 이 아직 받지 않는 새 종류)은 커밋이 아니라
     * 이 호출에서 {@code DataIntegrityViolationException} 으로 나간다 — 부르는 쪽이 같은 저장 단계 안에서 사유로 가른다.
     */
    void append(Claim claim, Kind kind);

    List<ClaimDecisionHistory> findByClaimId(long claimId);
}
