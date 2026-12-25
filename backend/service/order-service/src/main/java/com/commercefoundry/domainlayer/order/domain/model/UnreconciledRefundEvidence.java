package com.commercefoundry.domainlayer.order.domain.model;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 결제사 잔액으로 대조할 수 없는 결제의 결제사 밖 환불을 확정하는 운영자 근거 (#879) — 누가 · 왜 · 언제 · 어떤 이체로 돌려줬는지다. 네 칸은 전부 있거나 근거 자체가 없다(null).
 * payment 원장의 근거 기록에 그대로 남고 order 는 저장하지 않는다(사유만 클레임 결정 사유로도 남는다). 환불액은 여기 없다 — 저장된 클레임 값을 쓴다.
 *
 * <p>사유 · 이체 확인번호의 형식 검증은 요청 DTO 와 payment 의 몫이다. <b>{@link #toString()} · 예외 문구에 값을 싣지 않는다</b> — 원문이 로그에 남지 않게 한다.
 *
 * @param actorId 인증 · {@code SETTLEMENT_MANAGE} 인가를 마친 관리자 아이디 (JWT)
 * @param reason 처리 사유 원문 — 클레임 결정 사유와 같은 값이다. 다듬지 않는다
 * @param refundedOn 실제로 환불한 날짜 — 허용 범위(결제 승인일 이후 · 오늘 이전)는 payment 가 판정한다
 * @param transferReference 이체 확인번호
 */
public record UnreconciledRefundEvidence(long actorId, String reason, LocalDate refundedOn, String transferReference) {

    public UnreconciledRefundEvidence {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(refundedOn, "refundedOn");
        Objects.requireNonNull(transferReference, "transferReference");
        if (actorId <= 0) {
            throw new IllegalArgumentException("positive actorId required");
        }
    }

    @Override
    public String toString() {
        return "UnreconciledRefundEvidence[redacted]";
    }
}
