package com.commercefoundry.domainlayer.payment.domain.model;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/**
 * 기간 안에 승인을 요청한 결제 시도의 통화별 결과 건수 — 상태를 바꾸지 않는 읽기 결과다 (#224). 급증 여부는 판정하지 않는다.
 *
 * @param currencies 실패나 승인이 하나라도 있는 통화만, 통화 코드 오름차순
 */
public record PaymentApprovalOutcomes(List<CurrencyOutcome> currencies) {

    public PaymentApprovalOutcomes {
        currencies = List.copyOf(currencies);
    }

    /**
     * 건수는 시도 수가 아니라 서로 다른 주문 수다. 실패한 뒤 다시 결제해 성공한 주문은 양쪽에 센다.
     *
     * @param failedOrderCount    {@link PaymentStatus#FAILED} 시도가 있는 주문 수
     * @param approvedOrderCount  정상 승인된 시도가 있는 주문 수 (늦은 승인 · 늦은 승인을 취소한 시도는 제외)
     * @param lastFailedAttemptAt 실패 시도의 승인 요청 시작 시각 최댓값. 실패가 없으면 null
     */
    public record CurrencyOutcome(CurrencyCode currency, long failedOrderCount, long approvedOrderCount, Instant lastFailedAttemptAt) {
    }
}
