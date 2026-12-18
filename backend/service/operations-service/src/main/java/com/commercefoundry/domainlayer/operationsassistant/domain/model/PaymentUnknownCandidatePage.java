package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * payment 원천 {@code unknown-candidates} 한 쪽 (#224 P3-1 PR-C).
 *
 * <p>원천은 승인 요청 시작 시각 · 결제 아이디 오름차순이고 커서가 없다. 다음 쪽은 {@link #lastApprovalStartedAt} 부터 다시 읽는다 —
 * 같은 시각의 결제가 다시 올 수 있으므로 부른 쪽(순회)이 결제 아이디로 중복을 거른다.
 *
 * @param candidates 원천 순서 그대로의 후보
 * @param lastApprovalStartedAt 이 쪽 원시 응답의 마지막 승인 요청 시작 시각(다음 쪽 시작). 빈 쪽이면 null
 * @param truncated 반환 상한을 넘는 후보가 더 있는지
 */
public record PaymentUnknownCandidatePage(List<PaymentUnknownCandidate> candidates, Instant lastApprovalStartedAt, boolean truncated) {

    public PaymentUnknownCandidatePage {
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        var expected = candidates.isEmpty() ? null : candidates.getLast().approvalStartedAt();
        if (!Objects.equals(expected, lastApprovalStartedAt)) {
            throw new IllegalArgumentException("lastApprovalStartedAt");
        }
        if (truncated && candidates.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
    }
}
