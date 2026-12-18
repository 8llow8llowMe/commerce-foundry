package com.commercefoundry.domainlayer.order.application.command;

import java.time.Duration;
import java.time.Instant;

/**
 * 결제 후 취소 접수 시각 범위 [fromInclusive, cutoffExclusive), 회원별 서로 다른 취소 주문 수의 하한, 회원 아이디 keyset 커서와 반환 상한 (#224).
 * 몇 번부터 "반복"인지와 누구에게 알릴지는 호출자가 정한다.
 */
public record RepeatedCancellationMemberQuery(Instant fromInclusive, Instant cutoffExclusive, int minOrders, long afterMemberId, int limit) {

    private static final int MIN_ORDERS_LOWER = 2;
    private static final int MIN_ORDERS_UPPER = 100;
    private static final int MAX_LIMIT = 50;
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    public RepeatedCancellationMemberQuery {
        if (!validInstant(fromInclusive) || !validInstant(cutoffExclusive) || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("취소 접수 시각 범위는 1970년 이후의 마이크로초 정밀도로 최대 31일까지 지정해야 합니다.");
        }
        if (minOrders < MIN_ORDERS_LOWER || minOrders > MIN_ORDERS_UPPER) {
            throw new IllegalArgumentException("취소 주문 수 하한은 2~100이어야 합니다.");
        }
        if (afterMemberId < 0) {
            throw new IllegalArgumentException("회원 커서는 0 이상이어야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~50이어야 합니다.");
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
