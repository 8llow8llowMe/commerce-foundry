package com.commercefoundry.domainlayer.order.application.command;

import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.Objects;

/**
 * 어드민 주문 정리 실행 (#695 PR-3, {@code order-flow-guide.md} §5 "주문 정리"). 세 기대값은 운영자가 본 미리보기 값 그대로다 — 서버가 잠근 뒤 다시 판정해 하나라도 다르면 409 다.
 *
 * @param expectedVersion 미리보기의 {@code version}
 * @param expectedOrderStatus 미리보기의 {@code orderStatus}
 * @param expectedAction 미리보기의 {@code action}
 * @param reason 판단 근거 (1~200자)
 */
public record ClaimOrderSettlementCommand(long claimId, long expectedVersion, OrderStatus expectedOrderStatus, Action expectedAction, String reason) {
    public ClaimOrderSettlementCommand {
        Objects.requireNonNull(expectedOrderStatus, "expectedOrderStatus");
        Objects.requireNonNull(expectedAction, "expectedAction");
        Objects.requireNonNull(reason, "reason");
    }
}
