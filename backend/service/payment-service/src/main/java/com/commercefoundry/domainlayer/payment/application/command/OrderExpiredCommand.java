package com.commercefoundry.domainlayer.payment.application.command;

import java.util.Objects;
import java.util.UUID;

/**
 * order 의 주문 만료 이벤트({@code order-expired}, #892). 결제하지 않아 결제 기한으로 만료된 주문의 결제 시도를 정리한다 ({@code payment-guide.md} §5-1).
 *
 * @param eventId 봉투 이벤트 아이디 — 진단용. 중복 처리는 결제 상태가 막는다(inbox 를 두지 않는다)
 * @param orderId 만료된 주문 아이디
 */
public record OrderExpiredCommand(UUID eventId, long orderId) {

    public OrderExpiredCommand {
        Objects.requireNonNull(eventId, "eventId");
        if (orderId <= 0) {
            throw new IllegalArgumentException("orderId 는 양수여야 합니다");
        }
    }
}
