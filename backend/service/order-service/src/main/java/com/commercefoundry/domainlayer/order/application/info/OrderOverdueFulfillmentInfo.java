package com.commercefoundry.domainlayer.order.application.info;

import java.time.Instant;
import java.util.List;

/**
 * 주문에 출고가 반영되지 않은 후보. 송장 등록·실제 출고·출고 기한은 별도 근거로 확인한다.
 * @param candidates 지정한 승인 범위의 후보. 승인 시각 오름차순, 같은 시각이면 주문 ID 오름차순
 * @param truncated 반환 상한을 넘긴 후보가 있는지
 * @param missingApprovalEvidence 현재 출고 대기 조건은 충족하지만 승인 시각의 근거가 없는 주문이 있는지. 시각이 없어 날짜 범위를 적용하지 않는다.
 */
public record OrderOverdueFulfillmentInfo(List<Candidate> candidates, boolean truncated, boolean missingApprovalEvidence) {

    public OrderOverdueFulfillmentInfo {
        candidates = List.copyOf(candidates);
    }

    public record Candidate(long orderId, Instant approvedAt) {
    }
}
