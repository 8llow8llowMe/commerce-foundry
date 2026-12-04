package com.commercefoundry.domainlayer.reorderexplanation.domain.model;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.util.Objects;

public record ReorderExplanationRegistration(Key key, long requestedByMemberId, long jobId) {

    public ReorderExplanationRegistration {
        Objects.requireNonNull(key);
        if (requestedByMemberId <= 0 || jobId <= 0) {
            throw new IllegalArgumentException("설명 등록의 요청자와 작업 식별자는 양수여야 합니다.");
        }
    }
}
