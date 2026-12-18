package com.commercefoundry.domainlayer.paymentobservation.application.info;

import java.time.Instant;
import java.util.List;

/**
 * 결과 미확정 결제 후보 (#224). 결제키 · 금액 · 주문/회원 아이디 · 사유 원문은 담지 않는다.
 *
 * @param candidates 마지막 승인 요청 시작 시각 오름차순, 같은 시각이면 결제 아이디 오름차순
 * @param truncated  반환 상한을 넘는 후보가 더 있는지
 */
public record PaymentUnknownCandidateInfo(List<Candidate> candidates, boolean truncated) {

    public PaymentUnknownCandidateInfo {
        candidates = List.copyOf(candidates);
    }

    public record Candidate(long paymentId, Instant approvalStartedAt, Reason unknownReason) {
    }

    /**
     * 이 API 가 내보내는 고정 사유 코드. 결제 내부 사유({@code PaymentUnknownReason})와 같은 이름이지만 계약은 이 목록이 정한다 —
     * 결제 쪽에 사유가 늘면 Facade 의 매핑 switch 가 컴파일되지 않아 계약을 먼저 정하게 된다.
     */
    public enum Reason {
        TIMEOUT,
        SERVER_ERROR,
        ALREADY_PROCESSED,
        CONTRACT,
        APPROVAL_MISMATCH,
        STALE_IN_PROGRESS,
        MANUAL_REVIEW
    }
}
