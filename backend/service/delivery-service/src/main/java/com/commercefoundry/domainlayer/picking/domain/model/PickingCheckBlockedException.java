package com.commercefoundry.domainlayer.picking.domain.model;

import java.util.Objects;

/**
 * 이 출고 묶음에서는 검수할 수 없는 주문 — 닫힌 묶음이거나, 열린 묶음이지만 그 주문을 점유하지 않는다(이행 때 밀린 레거시 대상 행, #742).
 * 검수 기록을 남기지 않는 거절이라 실패 사유({@link PickingCheck.Failure})가 아니다.
 *
 * <p>domain 소유 예외다. domain 은 application 의 오류 코드를 모르므로 묶음 · 주문 아이디와 거절 이유만 싣고, 업무 오류 코드(409)는
 * 이 예외를 받은 Processor 가 붙인다({@code coding-conventions.md} §8-1). Processor 가 바꾸지 않고 흘리면 500 이 되므로 반드시 잡는다.
 */
public class PickingCheckBlockedException extends RuntimeException {

    private final long batchId;
    private final long orderId;
    private final Reason reason;

    public PickingCheckBlockedException(long batchId, long orderId, Reason reason) {
        super("출고 묶음에서 검수할 수 없는 주문입니다. batchId=" + batchId + ", orderId=" + orderId + ", reason=" + reason);
        this.batchId = batchId;
        this.orderId = orderId;
        this.reason = Objects.requireNonNull(reason, "reason");
    }

    public long batchId() {
        return batchId;
    }

    public long orderId() {
        return orderId;
    }

    public Reason reason() {
        return reason;
    }

    /** 검수를 막은 이유. */
    public enum Reason {
        /** 묶음이 닫혔다 — 닫힌 묶음은 조회 · 피킹 리스트만 된다. */
        BATCH_CLOSED,
        /** 열린 묶음의 대상 주문이지만 이 묶음이 점유하지 않는다 — 이 묶음에서는 검수하지 않고 새 묶음에서 작업한다. */
        ORDER_NOT_HELD
    }
}
