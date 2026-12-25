package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import java.util.List;
import java.util.Objects;

/**
 * order 원천 {@code high-value-review-candidates} 한 쪽 (#224).
 *
 * <p>원천은 주문 아이디 오름차순 keyset 이다. 다음 쪽은 이 쪽 마지막 주문 아이디를 {@code afterOrderId} 로 넘겨 읽는다.
 *
 * @param candidates 원천 순서 그대로의 주문(주문 아이디 엄격한 오름차순)
 * @param truncated 이 쪽 뒤에 주문이 더 있는지
 */
public record HighValueOrderCandidatePage(List<HighValueOrderCandidate> candidates, boolean truncated) {

    public HighValueOrderCandidatePage {
        candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
        if (truncated && candidates.isEmpty()) {
            throw new IllegalArgumentException("truncated");
        }
        for (int index = 1; index < candidates.size(); index++) {
            if (candidates.get(index).orderId() <= candidates.get(index - 1).orderId()) {
                throw new IllegalArgumentException("candidates");
            }
        }
    }
}
