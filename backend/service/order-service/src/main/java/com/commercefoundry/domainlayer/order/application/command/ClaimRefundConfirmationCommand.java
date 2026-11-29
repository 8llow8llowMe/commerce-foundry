package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundChannel;
import java.util.Objects;

/**
 * 어드민 수동 환불 확정 (#17 A3 · #693). 확정 전에 {@code channel} 로 payment 에 외부 확인 환불을 기록한다 — 결제 아이디 · 주문 아이디 · 환불액은 받지 않고 저장된 클레임에서 꺼낸다.
 *
 * @param expectedVersion 운영자가 본 상세의 {@code recovery.version}
 * @param reason 판단 근거 (1~200자)
 * @param channel 운영자가 실제로 환불한 경로 — payment 가 답한 경로가 정본이라 확정 기록과 다를 수 있다
 */
public record ClaimRefundConfirmationCommand(long claimId, long expectedVersion, String reason, ManualRefundChannel channel) {
    public ClaimRefundConfirmationCommand {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(channel, "channel");
    }
}
