package com.commercefoundry.domainlayer.order.application.command;

import java.time.Duration;
import java.time.Instant;

/** 반품 접수 시각 범위 [fromInclusive, cutoffExclusive)와 반환 상한. 검토 기준은 호출자가 정한다. */
public record UnresolvedReturnReviewQuery(Instant fromInclusive, Instant cutoffExclusive, int limit) {

    private static final int MAX_LIMIT = 50;
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    public UnresolvedReturnReviewQuery {
        if (!validInstant(fromInclusive) || !validInstant(cutoffExclusive) || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("반품 접수 시각 범위는 1970년 이후의 마이크로초 정밀도로 최대 31일까지 지정해야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~50이어야 합니다.");
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
