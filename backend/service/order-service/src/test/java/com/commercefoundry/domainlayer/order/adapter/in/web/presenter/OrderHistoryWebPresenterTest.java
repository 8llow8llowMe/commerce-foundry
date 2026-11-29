package com.commercefoundry.domainlayer.order.adapter.in.web.presenter;

import static com.commercefoundry.domainlayer.order.support.OrderFixtures.address;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.domesticQuote;
import static com.commercefoundry.domainlayer.order.support.OrderFixtures.quoteLine;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.adapter.in.web.dto.item.OrderLineItem;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderDetailResponse;
import com.commercefoundry.domainlayer.order.application.info.OrderCustomerDetailInfo;
import com.commercefoundry.domainlayer.order.domain.model.Order;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 고객 주문 상세의 일부 취소 칸 (#684 PR-4b) — {@code partialCancelable} 과 {@code items[].canceledQuantity}(상세는 0 이상, 주문 생성 · 미리보기 응답은 null).
 * 테스트 값은 모두 가짜다.
 */
class OrderHistoryWebPresenterTest {

    private final OrderQuoteWebPresenter quotePresenter = new OrderQuoteWebPresenter();
    private final Order order = Order.place(1L, 7L, domesticQuote(quoteLine(9001, 40_000, 1), quoteLine(9002, 10_000, 2)), new AtomicLong(100)::incrementAndGet,
        address("KR"), 99L, Instant.parse("2026-12-01T00:30:00Z"));

    @Test
    @DisplayName("상세 — 판정 칸을 옮기고, 항목별 취소 수량은 주문 순서대로 싣는다(취소가 없는 항목은 0). 주문 수량 · 줄 금액은 주문 시점 그대로다")
    void detailCarriesPartialCancelableAndCanceledQuantities() {
        OrderDetailResponse response = new OrderHistoryWebPresenter(quotePresenter)
            .toDetailResponse(new OrderCustomerDetailInfo(order, true, true, Map.of(order.itemIds().get(1), 1)));

        assertThat(response.cancelable()).isTrue();
        assertThat(response.partialCancelable()).isTrue();
        assertThat(response.items()).extracting(OrderLineItem::orderItemId, OrderLineItem::quantity, OrderLineItem::canceledQuantity).containsExactly(
            org.assertj.core.groups.Tuple.tuple(String.valueOf(order.itemIds().get(0)), 1, 0),
            org.assertj.core.groups.Tuple.tuple(String.valueOf(order.itemIds().get(1)), 2, 1));
        assertThat(response.items().get(1).lineAmount().amount()).isEqualTo(20_000L);
    }

    @Test
    @DisplayName("주문 생성 응답 · 주문서 미리보기 항목의 취소 수량은 null 이다(그 응답은 취소 수량을 싣지 않는다)")
    void createAndQuoteResponsesLeaveCanceledQuantityNull() {
        assertThat(new OrderWebPresenter(quotePresenter).toResponse(order).items()).extracting(OrderLineItem::canceledQuantity).containsOnlyNulls();
        assertThat(quotePresenter.toLineItems(order.quote().lines())).extracting(OrderLineItem::canceledQuantity).containsOnlyNulls();
    }
}
