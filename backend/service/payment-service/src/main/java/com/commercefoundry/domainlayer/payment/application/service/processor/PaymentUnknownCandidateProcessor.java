package com.commercefoundry.domainlayer.payment.application.service.processor;

import com.commercefoundry.domainlayer.payment.application.port.out.PaymentUnknownCandidatePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결과 미확정 결제 후보 읽기 (#224) — paymentobservation Facade 만 부른다. 상태 전이 · PG 호출 · outbox 가 없는 읽기 한 문장이다.
 * 범위 · 상한의 계약 검증(400)은 API 를 소유한 paymentobservation 이 먼저 한다. 여기 검사는 호출 실수를 막는 방어선이다.
 */
@Component
@RequiredArgsConstructor
public class PaymentUnknownCandidateProcessor {

    private final PaymentUnknownCandidatePort port;

    @Transactional(readOnly = true, timeout = 2)
    public PaymentUnknownCandidates findUnknownCandidates(
        Instant fromInclusive, Instant cutoffExclusive, int limit, PaymentUnknownCandidates.Cursor after
    ) {
        if (fromInclusive == null || cutoffExclusive == null || !fromInclusive.isBefore(cutoffExclusive) || limit < 1 || limit == Integer.MAX_VALUE
            || after != null && !after.isInWindow(fromInclusive, cutoffExclusive)) {
            throw new IllegalArgumentException("결과 미확정 후보 조회 범위가 올바르지 않습니다.");
        }
        // 한 건 더 읽어 잘림만 판정한다. 넘친 한 건은 응답에 싣지 않는다.
        var rows = port.findUnknownCandidates(fromInclusive, cutoffExclusive, limit + 1, after);
        return new PaymentUnknownCandidates(rows.stream().limit(limit).toList(), rows.size() > limit);
    }
}
