package com.commercefoundry.domainlayer.reorderexplanation.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/** 한 스냅숏과 레시피에서 최초 요청자가 고정한 설명 입력. */
public record ReorderExplanationInput(Key key, long requestedByMemberId, String factsJson, String inputHash, Instant createdAt) {

    public ReorderExplanationInput {
        Objects.requireNonNull(key);
        if (requestedByMemberId <= 0) {
            throw new IllegalArgumentException("설명 요청자는 양수여야 합니다.");
        }
        Objects.requireNonNull(factsJson);
        Objects.requireNonNull(inputHash);
        Objects.requireNonNull(createdAt);
    }

    public record Key(long skuId, Instant calculatedAt, String recipeVersion) {

        private static final Pattern RECIPE_VERSION = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

        public Key {
            if (skuId <= 0 || calculatedAt == null || calculatedAt.getNano() % 1_000 != 0
                || recipeVersion == null || !RECIPE_VERSION.matcher(recipeVersion).matches()) {
                throw new IllegalArgumentException("설명 입력 키가 올바르지 않습니다.");
            }
        }
    }
}
