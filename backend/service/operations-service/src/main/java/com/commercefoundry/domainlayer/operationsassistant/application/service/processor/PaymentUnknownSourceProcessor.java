package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.application.port.out.PaymentUnknownSourcePort;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidate.Cursor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.PaymentUnknownCandidatePage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결과 미확정 결제 원천 한 쪽 조회 (#224 P3-1 PR-C). 원천 계약(승인 요청 시작 시각 범위 · 1970-01-01Z 이후 · 최대 366일 · 마이크로초 · 컷오프는 원천 현재 시각 이하 ·
 * 상한 1~50) 밖의 요청은 부르기 전에 막는다. 판정 · 쪽 이음은 하지 않는다 — {@link PaymentUnknownStuckFindingProcessor} 와 순회가 한다.
 */
@Component
@RequiredArgsConstructor
public class PaymentUnknownSourceProcessor {

    private static final Duration MAX_WINDOW = Duration.ofDays(366);
    private static final int MAX_LIMIT = 50;

    private final PaymentUnknownSourcePort source;
    private final Clock clock;

    /**
     * 원격 호출이라 DB 트랜잭션 안에서 부르면 실패한다(NEVER) — 커넥션을 쥔 채 payment 응답을 기다리지 않는다.
     *
     * @throws IllegalArgumentException 범위 · 상한이 원천 계약 밖이거나 컷오프가 지금보다 뒤인 경우(원천을 부르지 않는다)
     * @throws com.commercefoundry.domainlayer.operationsassistant.application.exception.PaymentUnknownSourceException 원천 실패 · 계약 위반
     */
    @Transactional(propagation = Propagation.NEVER)
    public PaymentUnknownCandidatePage readCandidates(Instant fromInclusive, Instant cutoffExclusive, int limit, Cursor after) {
        if (!validInstant(fromInclusive) || !validInstant(cutoffExclusive) || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("승인 요청 시작 시각 범위는 1970년 이후의 마이크로초 정밀도로 최대 366일까지 지정해야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~50이어야 합니다.");
        }
        if (cutoffExclusive.isAfter(clock.instant())) {
            throw new IllegalArgumentException("승인 요청 시작 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        if (after != null && !after.isInWindow(fromInclusive, cutoffExclusive)) {
            throw new IllegalArgumentException("결제 후보 커서는 조회 범위 안이어야 합니다.");
        }
        return source.readCandidates(fromInclusive, cutoffExclusive, limit, after);
    }

    private static boolean validInstant(Instant value) {
        return value != null && !value.isBefore(Instant.EPOCH) && value.getNano() % 1_000 == 0;
    }
}
