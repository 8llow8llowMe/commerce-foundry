package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import com.commercefoundry.domainlayer.order.domain.model.UnreconciledRefundEvidence;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 어드민 수동 환불 확정 (#17 A3 · #693). 확정 전에 {@code channel} 로 payment 에 외부 확인 환불을 기록한다 — 결제 아이디 · 주문 아이디 · 환불액은 받지 않고 저장된 클레임에서 꺼낸다.
 * {@code refundedOn} · {@code transferReference} 는 대조 불가 결제의 결제사 밖 환불 근거다 (#879) — 둘 다 null 이거나 둘 다 있다.
 *
 * <p>{@link #toString()} 에 {@code reason} · {@code transferReference} 를 싣지 않는다 — 원문을 로그에 남기지 않는다.
 *
 * @param expectedVersion 운영자가 본 상세의 {@code recovery.version}
 * @param reason 판단 근거 (1~200자)
 * @param channel 운영자가 실제로 환불한 경로 — payment 가 답한 경로가 정본이라 확정 기록과 다를 수 있다
 * @param refundedOn 실제로 환불한 날짜 — 근거가 없으면 null
 * @param transferReference 이체 확인번호 — 근거가 없으면 null
 */
public record ClaimRefundConfirmationCommand(
    long claimId, long expectedVersion, String reason, ManualRefundChannel channel, LocalDate refundedOn, String transferReference
) {
    public ClaimRefundConfirmationCommand {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(channel, "channel");
        if ((refundedOn == null) != (transferReference == null)) {
            throw new IllegalArgumentException("refundedOn and transferReference must be given together");
        }
    }

    /**
     * 받은 근거 — 없으면 null 이다. payment 에 실을지는 {@code ClaimRefundConfirmationPaymentProcessor} 가 정한다.
     *
     * @param adminId 인증 · 인가를 마친 관리자 아이디 (JWT) — 본문으로 받지 않는다
     */
    public UnreconciledRefundEvidence evidenceBy(long adminId) {
        return refundedOn == null ? null : new UnreconciledRefundEvidence(adminId, reason, refundedOn, transferReference);
    }

    @Override
    public String toString() {
        return "ClaimRefundConfirmationCommand[claimId=%s, expectedVersion=%s, channel=%s, evidence=%s]".formatted(claimId, expectedVersion, channel,
            refundedOn == null ? "absent" : "present");
    }
}
