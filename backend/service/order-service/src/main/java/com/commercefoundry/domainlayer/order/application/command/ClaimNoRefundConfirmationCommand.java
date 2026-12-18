package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.domainlayer.order.domain.model.ManualNoRefundSource;
import java.util.Objects;

/**
 * 어드민 '환불 없음' 수동 확정 (#795). 확정 전에 {@code evidenceSource} · {@code reason} 으로 payment 에 수동 무환불 봉인을 요청한다 — 결제 아이디 · 주문 아이디 · 환불액은
 * 받지 않고 저장된 클레임에서 꺼낸다. 관리자 아이디는 JWT 에서만 오고 이 명령에 없다.
 *
 * <p>{@link #toString()} 에 {@code reason} 을 싣지 않는다 — payment 근거 메모 원문이라 로그에 남기지 않는다.
 *
 * @param expectedVersion 운영자가 본 상세의 {@code recovery.version}
 * @param reason 확인 메모 원문 (1~200자) — payment 근거 메모이자 클레임 결정 사유다. 다듬지 않는다
 * @param evidenceSource 운영자가 무환불을 확인한 출처
 */
public record ClaimNoRefundConfirmationCommand(long claimId, long expectedVersion, String reason, ManualNoRefundSource evidenceSource) {
    public ClaimNoRefundConfirmationCommand {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(evidenceSource, "evidenceSource");
    }

    @Override
    public String toString() {
        return "ClaimNoRefundConfirmationCommand[claimId=%s, expectedVersion=%s, evidenceSource=%s]".formatted(claimId, expectedVersion, evidenceSource);
    }
}
