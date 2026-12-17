package com.commercefoundry.domainlayer.picking.application.info;

import java.util.List;

/** 주문별로 그 주문을 담은(점유한) 열린 출고 묶음 — 요청 순서(같은 주문은 처음 나온 자리) 그대로다. 주문이 있는지는 판정하지 않는다. */
public record PickingHoldingsInfo(List<Holding> holdings) {

    public PickingHoldingsInfo {
        holdings = List.copyOf(holdings);
    }

    /** @param batchId 이 주문을 점유한 열린 묶음 아이디 — 점유가 없으면 null */
    public record Holding(long orderId, Long batchId) {
    }
}
