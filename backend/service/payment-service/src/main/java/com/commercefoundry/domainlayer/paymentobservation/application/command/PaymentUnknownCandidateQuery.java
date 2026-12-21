package com.commercefoundry.domainlayer.paymentobservation.application.command;

import java.time.Duration;
import java.time.Instant;

/**
 * 결과 미확정 결제 후보 조회 조건 — 마지막 승인 요청 시작 시각 [fromInclusive, cutoffExclusive) 와 반환 상한 (#224).
 * 시각은 마이크로초 정밀도(PostgreSQL 저장 정밀도)이고 기간은 최대 366일, 상한은 1~50이다. 컷오프가 현재 시각 이하인지는 Facade 가 Clock 으로 본다.
 */
public record PaymentUnknownCandidateQuery(Instant fromInclusive, Instant cutoffExclusive, int limit, Instant afterApprovalStartedAt, Long afterPaymentId) {

    public static final int MAX_LIMIT = 50;
    public static final Duration MAX_WINDOW = Duration.ofDays(366);

    public PaymentUnknownCandidateQuery {
        // 하한 1970-01-01Z 는 order 의 #224 원천 조회(§1-5d · §1-5f)와 같다 — 저장할 수 없는 먼 시각이 503 이 아니라 400 으로 끝난다.
        if (!microsecondPrecision(fromInclusive) || !microsecondPrecision(cutoffExclusive) || fromInclusive.isBefore(Instant.EPOCH)
            || !fromInclusive.isBefore(cutoffExclusive)
            || Duration.between(fromInclusive, cutoffExclusive).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("승인 요청 시작 시각 범위는 마이크로초 정밀도로 1970-01-01 이후로 최대 366일까지 지정해야 합니다.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("반환 상한은 1~50이어야 합니다.");
        }
        if ((afterApprovalStartedAt == null) != (afterPaymentId == null)
            || afterApprovalStartedAt != null && (!microsecondPrecision(afterApprovalStartedAt) || afterPaymentId <= 0
                || afterApprovalStartedAt.isBefore(fromInclusive) || !afterApprovalStartedAt.isBefore(cutoffExclusive))) {
            throw new IllegalArgumentException("결제 후보 커서는 조회 범위 안의 시각과 양의 결제 아이디로 지정해야 합니다.");
        }
    }

    private static boolean microsecondPrecision(Instant value) {
        return value != null && value.getNano() % 1_000 == 0;
    }

    @Override
    public String toString() {
        return "PaymentUnknownCandidateQuery[fromInclusive=" + fromInclusive + ", cutoffExclusive=" + cutoffExclusive
            + ", limit=" + limit + ", afterApprovalStartedAt=" + afterApprovalStartedAt + "]";
    }
}
