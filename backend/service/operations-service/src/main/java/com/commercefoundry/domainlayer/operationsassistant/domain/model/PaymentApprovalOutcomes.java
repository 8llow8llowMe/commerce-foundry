package com.commercefoundry.domainlayer.operationsassistant.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * payment 원천이 준 기간 안 결제 승인 결과의 통화별 주문 수 (#224, payment {@code approval-outcomes}). 급증 판정이 아닌 원천 사실이다.
 * 결제키 · 결제/주문/회원 아이디 · 금액 · 실패 코드 · PG 메시지는 원천이 주지 않는다.
 *
 * @param currencies 실패나 승인이 하나라도 있는 통화만, 통화 코드 오름차순(중복 없음)
 */
public record PaymentApprovalOutcomes(List<CurrencyOutcome> currencies) {

    public PaymentApprovalOutcomes {
        currencies = List.copyOf(Objects.requireNonNull(currencies, "currencies"));
        for (int index = 1; index < currencies.size(); index++) {
            if (currencies.get(index - 1).currency().name().compareTo(currencies.get(index).currency().name()) >= 0) {
                throw new IllegalArgumentException("currencies");
            }
        }
    }

    /** 마지막 실패 시각이 모두 요청 범위 {@code [fromInclusive, cutoffExclusive)} 안인지 본다. 밖이면 원천 계약 위반이다. */
    public void requireWithin(Instant fromInclusive, Instant cutoffExclusive) {
        for (var outcome : currencies) {
            var lastFailedAt = outcome.lastFailedAttemptAt();
            if (lastFailedAt != null && (lastFailedAt.isBefore(fromInclusive) || !lastFailedAt.isBefore(cutoffExclusive))) {
                throw new IllegalArgumentException("lastFailedAttemptAt");
            }
        }
    }

    /**
     * 통화 하나의 승인 결과.
     *
     * @param failedOrderCount 승인이 실패한 시도가 있는 서로 다른 주문 수. 뒤에 다시 결제해 성공한 주문도 센다
     * @param approvedOrderCount 정상 승인된 시도가 있는 서로 다른 주문 수
     * @param lastFailedAttemptAt 실패 시도의 승인 요청 시작 시각 최댓값(마이크로초). 실패가 0이면 null 이고 아니면 반드시 있다
     */
    public record CurrencyOutcome(CurrencyCode currency, long failedOrderCount, long approvedOrderCount, Instant lastFailedAttemptAt) {

        public CurrencyOutcome {
            Objects.requireNonNull(currency, "currency");
            if (failedOrderCount < 0 || approvedOrderCount < 0 || failedOrderCount == 0 && approvedOrderCount == 0) {
                throw new IllegalArgumentException("orderCount");
            }
            if ((failedOrderCount == 0) != (lastFailedAttemptAt == null) || lastFailedAttemptAt != null && lastFailedAttemptAt.getNano() % 1_000 != 0) {
                throw new IllegalArgumentException("lastFailedAttemptAt");
            }
        }
    }
}
