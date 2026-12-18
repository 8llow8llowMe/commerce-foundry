package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * order 원천 {@code unresolved-return-review-candidates} 한 쪽 (#224 P2).
 *
 * <p>원천은 접수 시각 · 클레임 아이디 오름차순이고 커서가 접수 시각(포함) 하나라, 다음 쪽은 {@link #lastRequestedAt} 부터 다시 읽는다 —
 * 같은 접수 시각의 반품이 다시 올 수 있으므로 부른 쪽(순회)이 클레임 아이디로 중복을 거른다.
 *
 * @param candidates 원천 순서 그대로의 후보
 * @param lastRequestedAt 이 쪽 원시 응답의 마지막 접수 시각(다음 쪽 시작). 빈 쪽이면 null
 * @param truncated 반환 상한을 넘는 후보가 더 있는지
 */
public record UnresolvedReturnCandidatePage(List<UnresolvedReturnCandidate> candidates, Instant lastRequestedAt, boolean truncated) {

    public UnresolvedReturnCandidatePage {
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        var expected = candidates.isEmpty() ? null : candidates.getLast().requestedAt();
        if (!Objects.equals(expected, lastRequestedAt)) {
            throw new IllegalArgumentException("lastRequestedAt");
        }
        if (truncated && candidates.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
    }
}
