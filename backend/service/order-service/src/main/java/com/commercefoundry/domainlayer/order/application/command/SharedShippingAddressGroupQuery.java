package com.commercefoundry.domainlayer.order.application.command;

import java.time.Duration;
import java.time.Instant;

/**
 * 주문 생성 시각 범위 [fromInclusive, cutoffExclusive), 한 배송지의 서로 다른 회원 수 하한, 대표 주문 아이디 keyset 커서와 반환 상한 (#224).
 * 몇 명부터 살펴볼지와 누구에게 알릴지는 호출자가 정한다.
 */
public record SharedShippingAddressGroupQuery(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {

    /**
     * 하한은 3부터다. 어드민 주문 상세는 상세 주소를 가려서 보여 주는데, 2명부터 받으면 운영자가 본인 계정 하나로 주소를 넣어 가며
     * 다른 고객의 상세 주소를 맞혀 볼 수 있다.
     */
    private static final int MIN_MEMBERS_LOWER = 3;
    private static final int MIN_MEMBERS_UPPER = 100;
    /** 쪽마다 창 안 주문 전체를 다시 묶으므로 한 번에 많이 읽게 한다 — 묶음이 늘어도 집계 비용은 거의 같다. */
    private static final int MAX_LIMIT = 500;
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    public SharedShippingAddressGroupQuery {
        if (!validInstant(fromInclusive) || !validInstant(cutoffExclusive) || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("주문 생성 시각 범위는 1970년 이후의 마이크로초 정밀도로 최대 31일까지 지정해야 합니다.");
        }
        if (minMembers < MIN_MEMBERS_LOWER || minMembers > MIN_MEMBERS_UPPER) {
            throw new IllegalArgumentException("회원 수 하한은 3~100이어야 합니다.");
        }
        if (afterOrderId < 0) {
            throw new IllegalArgumentException("주문 커서는 0 이상이어야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~500이어야 합니다.");
        }
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
