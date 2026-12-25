package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentApprovalOutcomePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentApprovalOutcomes;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제 승인 결과 집계 읽기 (#224) — paymentobservation Facade 만 부른다. 상태 전이 · PG 호출 · outbox 가 없는 읽기 한 문장이다.
 * 범위의 계약 검증(400)은 API 를 소유한 paymentobservation 이 먼저 한다. 여기 검사는 호출 실수를 막는 방어선이다.
 */
@Component
@RequiredArgsConstructor
public class PaymentApprovalOutcomeProcessor {

    private final PaymentApprovalOutcomePort port;

    @Transactional(readOnly = true, timeout = 2)
    public PaymentApprovalOutcomes countOutcomes(Instant fromInclusive, Instant cutoffExclusive) {
        if (fromInclusive == null || cutoffExclusive == null || !fromInclusive.isBefore(cutoffExclusive)) {
            throw new IllegalArgumentException("결제 승인 결과 집계 범위가 올바르지 않습니다.");
        }
        return new PaymentApprovalOutcomes(port.countOutcomesByCurrency(fromInclusive, cutoffExclusive));
    }
}
