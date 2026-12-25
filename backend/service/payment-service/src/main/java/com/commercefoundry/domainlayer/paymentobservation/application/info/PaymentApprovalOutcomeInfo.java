package com.commercefoundry.domainlayer.paymentobservation.application.info;

import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/**
 * 기간 안 결제 승인 결과의 통화별 주문 수 (#224). 결제키 · 주문/회원/결제 아이디 · 금액 · 실패 코드 · PG 메시지는 담지 않는다.
 *
 * @param currencies 실패나 승인이 하나라도 있는 통화만, 통화 코드 오름차순
 */
public record PaymentApprovalOutcomeInfo(List<CurrencyOutcome> currencies) {

    public PaymentApprovalOutcomeInfo {
        currencies = List.copyOf(currencies);
    }

    public record CurrencyOutcome(CurrencyCode currency, long failedOrderCount, long approvedOrderCount, Instant lastFailedAttemptAt) {
    }
}
