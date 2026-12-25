package com.commercefoundry.domainlayer.order.application.port.out;

import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import java.time.Instant;
import java.util.List;

public interface HighValueOrderReviewQueryPort {

    /** 주문 아이디 오름차순으로 최대 {@code fetchLimit} 건. 잘림 판정용으로 부르는 쪽이 상한 + 1 을 넘긴다. */
    List<CandidateQueryResult> findCandidates(HighValueOrderReviewQuery query, int fetchLimit);

    record CandidateQueryResult(long orderId, Instant orderedAt) {
    }
}
