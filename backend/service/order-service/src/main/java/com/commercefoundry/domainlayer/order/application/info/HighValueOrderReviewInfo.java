package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;
import java.util.List;

/** 주문 아이디 오름차순의 고액 주문 검토 후보와 반환 상한 초과 여부 (#224). */
public record HighValueOrderReviewInfo(List<Candidate> candidates, boolean truncated) {

    public HighValueOrderReviewInfo {
        candidates = List.copyOf(candidates);
    }

    /** {@code orderedAt} 은 주문 생성 시각이다. 금액은 원천 밖으로 내보내지 않는다. */
    public record Candidate(long orderId, Instant orderedAt) {
    }
}
