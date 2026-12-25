package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.HighValueOrderSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.HighValueOrderCandidatePage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고액 주문 원천 한 쪽 조회 (#224). 원천 계약(주문 생성 시각 범위 · 1970-01-01Z 이후 · 최대 31일 · 마이크로초 · 컷오프는 원천 현재 시각 이하 ·
 * 통화별 하한 1 이상 · 커서 0 이상 · 상한 1~50) 밖의 요청은 부르기 전에 막는다. 판정 · 쪽 이음은 하지 않는다 — {@link HighValueOrderFindingProcessor} 와 순회가 한다.
 */
@Component
@RequiredArgsConstructor
public class HighValueOrderSourceProcessor {

    private static final Duration MAX_WINDOW = Duration.ofDays(31);
    private static final int MAX_LIMIT = 50;

    private final HighValueOrderSourcePort source;
    private final Clock clock;

    /**
     * 원격 호출이라 DB 트랜잭션 안에서 부르면 실패한다(NEVER) — 커넥션을 쥔 채 order 응답을 기다리지 않는다.
     *
     * @throws IllegalArgumentException 범위 · 하한 · 커서 · 상한이 원천 계약 밖이거나 컷오프가 지금보다 뒤인 경우(원천을 부르지 않는다)
     * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.HighValueOrderSourceException 원천 실패 · 계약 위반
     */
    @Transactional(propagation = Propagation.NEVER)
    public HighValueOrderCandidatePage readCandidates(
        Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
    ) {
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
        if (cutoffExclusive.isAfter(clock.instant())) {
            throw new IllegalArgumentException("주문 생성 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        return source.readCandidates(fromInclusive, cutoffExclusive, minKrwAmount, minUsdAmount, afterOrderId, limit);
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
