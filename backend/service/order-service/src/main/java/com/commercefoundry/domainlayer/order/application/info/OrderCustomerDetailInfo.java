package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.Order;
import java.util.Map;
import java.util.Objects;

/**
 * 고객 주문 상세 (#16 · #684 PR-4b) — 주문과 application 이 판정한 칸. 응답 모양은 Presenter 가 정한다.
 *
 * @param cancelable 지금 (전체) 취소를 요청할 수 있는가 — {@code OrderHistoryProcessor#cancelable} 규칙
 * @param partialCancelable 지금 일부 취소를 요청할 수 있는가 — 부분 취소 열림 · 결제 완료 · 거절된 결제 후 취소 없음. 결제수단은 보지 않는다({@code OrderHistoryProcessor#detail})
 * @param canceledQuantities 주문 항목 아이디 → 취소에 잡힌 수량(거절 밖 취소 — 환불이 기록된 취소 + 처리 중 · 환불 실패 취소). 취소가 없는 항목은 없다(0 으로 본다)
 */
public record OrderCustomerDetailInfo(Order order, boolean cancelable, boolean partialCancelable, Map<Long, Integer> canceledQuantities) {

    public OrderCustomerDetailInfo {
        Objects.requireNonNull(order, "order");
        canceledQuantities = Map.copyOf(canceledQuantities);
    }
}
