package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import java.util.List;

/** 기간 안 결제 승인 결과를 통화별로 한 문장으로 센다. 상태를 바꾸지 않는다. */
public interface PaymentApprovalOutcomePort {

    /**
     * 마지막 승인 요청 시작 시각이 [fromInclusive, cutoffExclusive) 인 시도의 실패 · 정상 승인 주문 수를 통화 코드 오름차순으로 센다.
     * 실패도 승인도 없는 통화는 넣지 않는다.
     */
    List<PaymentApprovalOutcomes.CurrencyOutcome> countOutcomesByCurrency(Instant fromInclusive, Instant cutoffExclusive);
}
