package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import java.time.Instant;
import java.util.List;

/** 접수 시각과 클레임 ID 순으로 정렬한 현재 반품 검토 후보와 반환 상한 초과 여부. */
public record UnresolvedReturnReviewInfo(List<Candidate> candidates, boolean truncated) {

    public UnresolvedReturnReviewInfo {
        candidates = List.copyOf(candidates);
    }

    /** 상태와 시도 횟수·다음 시각은 클레임에 저장된 관측값이다. 다음 시각에는 선점 기한이나 백오프가 포함된다. */
    public record Candidate(long claimId, long orderId, Claim.Status status, Instant requestedAt, Instant approvedAt, int attemptCount, Instant nextAttemptAt) {
    }
}
