package com.commercefoundry.domainlayer.fulfillmentevidence.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 주문 원천 {@code overdue-fulfillment-candidates} 한 쪽 (#224 P1-3) — 다른 컨텍스트(운영 비서 스캔)가 쪽을 이어 읽는 데 쓰는 읽기 전용 값이다.
 *
 * <p>원천은 승인 시각 · 주문 아이디 오름차순이고 커서가 승인 시각(포함) 하나라, 다음 쪽은 {@link #lastApprovedAt} 부터 다시 읽는다 —
 * 같은 승인 시각의 주문이 다시 올 수 있으므로 부른 쪽이 주문 아이디로 중복을 거른다.
 *
 * @param candidates 원천 순서 그대로의 후보
 * @param lastApprovedAt 이 쪽 원시 응답의 마지막 승인 시각(다음 쪽 시작). 빈 쪽이면 null
 * @param truncated 반환 상한을 넘는 후보가 더 있는지
 * @param missingApprovalEvidence 출고 대기 조건은 맞지만 승인 시각 근거가 없는 주문이 있는지(날짜 범위와 무관)
 */
public record OverdueFulfillmentCandidatePage(
    List<OverdueFulfillmentCandidate> candidates, Instant lastApprovedAt, boolean truncated, boolean missingApprovalEvidence
) {

    public OverdueFulfillmentCandidatePage {
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        var expected = candidates.isEmpty() ? null : candidates.getLast().approvedAt();
        if (!Objects.equals(expected, lastApprovedAt)) {
            throw new IllegalArgumentException("lastApprovedAt");
        }
        if (truncated && candidates.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
    }
}
