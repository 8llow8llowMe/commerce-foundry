package com.commercefoundry.domainlayer.order.application.model;

import com.commercefoundry.domainlayer.order.application.info.OrderStatusHistoryInfo;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 어드민 주문 상세 (#17) — 주문 · 상태 이력(오래된 것부터) · 지금 어드민이 바꿀 수 있는 다음 상태 · 항목별 취소 수량(#684 PR-3).
 *
 * @param canceledQuantities 주문 항목 아이디 → 취소에 잡힌 수량(거절 밖 취소 — 환불이 기록된 취소 + 처리 중 · 환불 실패 취소). 취소가 없는 항목은 없다(0 으로 본다)
 */
public record OrderAdminDetail(Order order, List<OrderStatusHistoryInfo> histories, Set<OrderStatus> nextStatuses, Map<Long, Integer> canceledQuantities) {

    public OrderAdminDetail {
        histories = List.copyOf(histories);
        nextStatuses = Set.copyOf(nextStatuses);
        canceledQuantities = Map.copyOf(canceledQuantities);
    }
}
