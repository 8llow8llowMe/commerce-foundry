package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.repository.PaymentUnknownCandidateRepository;
import com.commercefoundry.domainlayer.payment.application.port.out.PaymentUnknownCandidatePort;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentUnknownCandidates;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PaymentUnknownCandidateAdapter implements PaymentUnknownCandidatePort {

    private final PaymentUnknownCandidateRepository repository;

    @Override
    public List<PaymentUnknownCandidates.Candidate> findUnknownCandidates(
        Instant fromInclusive, Instant cutoffExclusive, int limit, PaymentUnknownCandidates.Cursor after
    ) {
        var bound = Limit.of(limit);
        var rows = after == null
            ? repository.findUnknownCandidates(fromInclusive, cutoffExclusive, bound)
            : repository.findUnknownCandidatesAfter(after.approvalStartedAt(), cutoffExclusive, after.paymentId(), bound);
        if (rows.stream().anyMatch(row -> row.getUnknownReason() == null || row.getApprovalStartedAt() == null)) {
            // DB 제약(ck_payment_unknown_fields · ck_payment_in_progress_fields)이 막는 행이다. 고정 사유 코드를 지어내거나 그 행만 빼지 않고 전체를 실패시킨다.
            // 메시지에 결제 아이디 · 행 값을 싣지 않는다.
            throw new DataIntegrityViolationException("결과 미확정 결제의 사유 또는 승인 시작 시각이 없습니다.");
        }
        return rows.stream()
            .map(row -> new PaymentUnknownCandidates.Candidate(row.getPaymentId(), row.getApprovalStartedAt(), row.getUnknownReason()))
            .toList();
    }
}
