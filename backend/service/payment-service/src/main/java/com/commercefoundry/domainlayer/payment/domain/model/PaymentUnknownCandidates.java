package com.commercefoundry.domainlayer.payment.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * 결과 미확정({@link PaymentStatus#UNKNOWN}) 결제 후보 한 묶음 — 상태를 바꾸지 않는 읽기 결과다. 사유 전부(MANUAL_REVIEW 포함)를 담는다.
 *
 * <p>{@code approvalStartedAt} 은 마지막 승인 요청 시작 시각이며 UNKNOWN 진입 시각이나 체류시간이 아니다. 후보는 {@code (approvalStartedAt, paymentId)} 오름차순이다.
 *
 * @param candidates 반환 상한까지의 후보
 * @param truncated  반환 상한을 넘는 후보가 더 있는지
 */
public record PaymentUnknownCandidates(List<Candidate> candidates, boolean truncated) {

    public PaymentUnknownCandidates {
        candidates = List.copyOf(candidates);
    }

    public record Candidate(long paymentId, Instant approvalStartedAt, PaymentUnknownReason reason) {
    }
}
