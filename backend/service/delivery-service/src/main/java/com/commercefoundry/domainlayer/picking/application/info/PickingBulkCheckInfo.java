package com.commercefoundry.domainlayer.picking.application.info;

import com.commercefoundry.domainlayer.picking.application.exception.PickingErrorCode;
import com.commercefoundry.domainlayer.picking.domain.model.PickingCheck;
import java.util.List;

/** 요청 순서로 정렬한 주문별 저장·재사용 결과, 저장 충돌, 또는 기록하지 않은 주문별 거절. */
public record PickingBulkCheckInfo(long batchId, List<OrderResult> results) {

    public sealed interface OrderResult permits Recorded, Conflict, Rejected {

        long orderId();

        boolean successful();
    }

    public record Recorded(long orderId, PickingCheck.Failure reason) implements OrderResult {

        @Override
        public boolean successful() {
            return reason == PickingCheck.Failure.NONE;
        }
    }

    public record Conflict(long orderId) implements OrderResult {

        @Override
        public boolean successful() {
            return false;
        }
    }

    /**
     * 이 주문은 검수 기록 없이 거절했다 — 같은 수량으로 다시 보내도 같다(예: {@link PickingErrorCode#ORDER_NOT_HELD} — 다른 묶음에서 작업할 주문).
     * 요청 전체를 멈추는 거절({@link PickingErrorCode#BATCH_CLOSED} 등)은 결과가 아니라 예외로 끝난다.
     */
    public record Rejected(long orderId, PickingErrorCode code) implements OrderResult {

        @Override
        public boolean successful() {
            return false;
        }
    }
}
