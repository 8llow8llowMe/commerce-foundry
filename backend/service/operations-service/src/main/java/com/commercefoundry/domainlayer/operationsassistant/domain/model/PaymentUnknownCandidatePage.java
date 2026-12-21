package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;

/**
 * payment 원천 {@code unknown-candidates} 한 쪽 (#224 P3-1 PR-C).
 *
 * @param candidates 원천 순서 그대로의 후보
 * @param truncated 반환 상한을 넘는 후보가 더 있는지
 */
public record PaymentUnknownCandidatePage(List<PaymentUnknownCandidate> candidates, boolean truncated) {

    public PaymentUnknownCandidatePage {
        candidates = List.copyOf(candidates);
    }

    /** 고정 창 · 쪽 크기 · 커서 뒤 엄격한 순서와 한 쪽 안의 결제 아이디 유일성을 확인한다. */
    public void validate(Instant fromInclusive, Instant cutoffExclusive, int limit, Cursor after) {
        if (limit < 1 || candidates.size() > limit || truncated && candidates.size() != limit) {
            throw new IllegalArgumentException("결제 후보의 쪽 크기가 올바르지 않습니다.");
        }
        var seen = new HashSet<Long>();
        var previous = after;
        for (var candidate : candidates) {
            var cursor = candidate.cursor();
            if (!cursor.isInWindow(fromInclusive, cutoffExclusive) || previous != null && !cursor.isAfter(previous)
                || !seen.add(candidate.paymentId())) {
                throw new IllegalArgumentException("결제 후보가 조회 범위 또는 정렬 계약과 다릅니다.");
            }
            previous = cursor;
        }
    }
}
