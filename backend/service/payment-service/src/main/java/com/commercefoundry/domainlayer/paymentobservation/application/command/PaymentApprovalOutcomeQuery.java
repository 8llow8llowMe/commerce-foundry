package com.commercefoundry.domainlayer.paymentobservation.application.command;

import java.time.Duration;
import java.time.Instant;

/**
 * 결제 승인 결과 집계 조건 — 마지막 승인 요청 시작 시각 [fromInclusive, cutoffExclusive) (#224).
 * 시각은 마이크로초 정밀도(PostgreSQL 저장 정밀도)이고 기간은 최대 24시간이다. 컷오프가 현재 시각 이하인지는 Facade 가 Clock 으로 본다.
 */
public record PaymentApprovalOutcomeQuery(Instant fromInclusive, Instant cutoffExclusive) {

    public static final Duration MAX_WINDOW = Duration.ofHours(24);

    public PaymentApprovalOutcomeQuery {
        if (!microsecondPrecision(fromInclusive) || !microsecondPrecision(cutoffExclusive) || fromInclusive.isBefore(Instant.EPOCH)
            || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("승인 요청 시작 시각 범위는 마이크로초 정밀도로 1970-01-01 이후로 최대 24시간까지 지정해야 합니다.");
        }
    }

    private static boolean microsecondPrecision(Instant value) {
        return value != null && value.getNano() % 1_000 == 0;
    }
}
