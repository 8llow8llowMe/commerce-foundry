package com.commercefoundry.domainlayer.conversation.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/** 재문의율을 관측된 두 건수의 정확한 비율로 보존한다. */
public record ConversationRecontactRate(long numeratorCount, long denominatorCount) {

    public ConversationRecontactRate {
        if (denominatorCount <= 0 || numeratorCount < 0 || numeratorCount > denominatorCount) {
            throw new IllegalArgumentException("Invalid recontact rate counts");
        }
    }

    public static Optional<ConversationRecontactRate> fromCounts(long recontactedCount, long eligibleTerminalCount) {
        if (eligibleTerminalCount == 0 && recontactedCount == 0) {
            return Optional.empty();
        }
        return Optional.of(new ConversationRecontactRate(recontactedCount, eligibleTerminalCount));
    }

    /** 이관률과 같은 공개 표현 — 0~1, 소수 넷째 자리 반올림(HALF_UP). */
    public BigDecimal toDecimal() {
        return BigDecimal.valueOf(numeratorCount).divide(BigDecimal.valueOf(denominatorCount), 4, RoundingMode.HALF_UP);
    }
}
