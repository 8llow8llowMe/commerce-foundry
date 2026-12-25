package com.commercefoundry.domainlayer.order.application.command;

import java.time.Duration;
import java.time.Instant;

/**
 * 주문 생성 시각 범위 [fromInclusive, cutoffExclusive), 통화별 결제 금액 하한(최소 화폐 단위 — KRW 원 · USD 센트), 주문 아이디 keyset 커서와 반환 상한 (#224).
 * 얼마부터 "고액"인지와 누구에게 알릴지는 호출자가 정한다.
 */
public record HighValueOrderReviewQuery(Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit) {

    private static final int MAX_LIMIT = 50;
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    public HighValueOrderReviewQuery {
        if (!validInstant(fromInclusive) || !validInstant(cutoffExclusive) || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("주문 생성 시각 범위는 1970년 이후의 마이크로초 정밀도로 최대 31일까지 지정해야 합니다.");
        }
        if (minKrwAmount < 1 || minUsdAmount < 1) {
            throw new IllegalArgumentException("통화별 결제 금액 하한은 최소 화폐 단위로 1 이상이어야 합니다.");
        }
        if (afterOrderId < 0) {
            throw new IllegalArgumentException("주문 커서는 0 이상이어야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~50이어야 합니다.");
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
