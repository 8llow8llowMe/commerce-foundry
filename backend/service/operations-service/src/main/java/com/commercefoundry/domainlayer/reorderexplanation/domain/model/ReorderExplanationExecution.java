package com.commercefoundry.domainlayer.reorderexplanation.domain.model;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** 호출 직전 커밋한 예약. 결과가 없는 예약도 재전송을 막는다. */
public record ReorderExplanationExecution(Key key, long jobId, UUID dispatchToken, Result result) {

    public ReorderExplanationExecution {
        Objects.requireNonNull(key);
        Objects.requireNonNull(dispatchToken);
        if (jobId <= 0) {
            throw new IllegalArgumentException("재주문 설명 작업 식별자는 양수여야 합니다.");
        }
    }

    public record Result(String explanation, Instant generatedAt) {

        public Result {
            Objects.requireNonNull(explanation);
            Objects.requireNonNull(generatedAt);
            if (explanation.isBlank() || explanation.length() > 400 || generatedAt.getNano() % 1_000 != 0) {
                throw new IllegalArgumentException("재주문 설명 결과가 올바르지 않습니다.");
            }
        }
    }
}
