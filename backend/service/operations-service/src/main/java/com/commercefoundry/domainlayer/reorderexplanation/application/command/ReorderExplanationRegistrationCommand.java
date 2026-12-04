package com.commercefoundry.domainlayer.reorderexplanation.application.command;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.time.Instant;
import java.util.Objects;

public record ReorderExplanationRegistrationCommand(Key key, long requestedByMemberId) {

    public ReorderExplanationRegistrationCommand(long skuId, Instant calculatedAt, long requestedByMemberId) {
        this(new Key(skuId, calculatedAt, "v1"), requestedByMemberId);
    }

    public ReorderExplanationRegistrationCommand {
        Objects.requireNonNull(key);
        if (requestedByMemberId <= 0) {
            throw new IllegalArgumentException("설명 요청자는 양수여야 합니다.");
        }
    }
}
