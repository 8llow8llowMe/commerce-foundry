package com.commercefoundry.domainlayer.payment.application.port.out;

import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates;
import java.time.Instant;
import java.util.List;

/** 결과 미확정 결제 후보를 한 문장으로 읽는다. 상태를 바꾸지 않는다. */
public interface PaymentUnknownCandidatePort {

    /**
     * 마지막 승인 요청 시작 시각이 [fromInclusive, cutoffExclusive) 인 UNKNOWN 결제를 {@code (approvalStartedAt, id)} 오름차순으로 최대 {@code limit} 건 읽는다.
     * 커서가 있으면 같은 범위에서 커서보다 뒤의 행만 읽는다.
     * 사유가 없는 행(DB 제약 {@code ck_payment_unknown_fields} 위반)이 있으면 사유를 지어내지 않고 {@code DataIntegrityViolationException} 으로 전체를 실패시킨다.
     */
    List<PaymentUnknownCandidates.Candidate> findUnknownCandidates(
        Instant fromInclusive, Instant cutoffExclusive, int limit, PaymentUnknownCandidates.Cursor after
    );
}
