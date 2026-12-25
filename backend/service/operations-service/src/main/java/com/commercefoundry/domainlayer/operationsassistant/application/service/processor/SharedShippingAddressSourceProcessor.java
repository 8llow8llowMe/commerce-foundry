package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.SharedShippingAddressSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.SharedShippingAddressGroupPage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 같은 배송지 묶음 원천 한 쪽 조회 (#224). 원천 계약(주문 생성 시각 범위 · 1970-01-01Z 이후 · 최대 31일 · 마이크로초 · 컷오프는 원천 현재 시각 이하 ·
 * 하한 3~100 · 커서 0 이상 · 상한 1~500) 밖의 요청은 부르기 전에 막는다. 판정 · 쪽 이음은 하지 않는다 — {@link SharedShippingAddressFindingProcessor} 와 순회가 한다.
 */
@Component
@RequiredArgsConstructor
public class SharedShippingAddressSourceProcessor {

    private static final Duration MAX_WINDOW = Duration.ofDays(31);
    /** order 원천과 같은 하한. 2 면 운영자가 본인 계정 하나로 가려진 다른 고객의 상세 주소를 맞혀 볼 수 있다. */
    private static final int MIN_MEMBERS_LOWER = 3;
    private static final int MIN_MEMBERS_UPPER = 100;
    private static final int MAX_LIMIT = 500;

    private final SharedShippingAddressSourcePort source;
    private final Clock clock;

    /**
     * 원격 호출이라 DB 트랜잭션 안에서 부르면 실패한다(NEVER) — 커넥션을 쥔 채 order 응답을 기다리지 않는다.
     *
     * @throws IllegalArgumentException 범위 · 하한 · 커서 · 상한이 원천 계약 밖이거나 컷오프가 지금보다 뒤인 경우(원천을 부르지 않는다)
     * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.SharedShippingAddressSourceException 원천 실패 · 계약 위반
     */
    @Transactional(propagation = Propagation.NEVER)
    public SharedShippingAddressGroupPage readGroups(Instant fromInclusive, Instant cutoffExclusive, int minMembers, long afterOrderId, int limit) {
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
        if (cutoffExclusive.isAfter(clock.instant())) {
            throw new IllegalArgumentException("주문 생성 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        return source.readGroups(fromInclusive, cutoffExclusive, minMembers, afterOrderId, limit);
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
