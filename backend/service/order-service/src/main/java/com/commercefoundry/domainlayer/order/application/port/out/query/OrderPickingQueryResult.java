package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.List;

/** 개인정보·가격·맞춤 제작 입력을 제외한 주문 시점 상품 스냅숏이다. 수량은 주문 수량 그대로다 — 취소 뒤 남은 수량은 Processor 가 뺀다(#684 PR-3). */
public record OrderPickingQueryResult(long orderId, OrderStatus status, String countryCode, List<Line> lines) {
    public OrderPickingQueryResult {
        lines = List.copyOf(lines);
    }

    /** @param orderItemId 주문 항목 아이디 — 취소 수량 합({@code ClaimRepositoryPort#sumCanceledQuantitiesByOrderIds})과 맞추는 키다 */
    public record Line(long orderItemId, long productId, long skuId, long quantity, boolean customOrder) { }
}
