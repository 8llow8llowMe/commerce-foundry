package com.commercefoundry.domainlayer.order.application.command;

import java.util.List;
import java.util.Objects;

/**
 * 결제 후 고객 부분 취소의 환불 미리보기 (#684 PR-4b, {@code order-flow-guide.md} §1-4 "미리보기"). 쓰지 않으므로 멱등 키 · 사유가 없다 — 판정 · 산식은 접수와 같다.
 * 항목 값 판정({@code ORDER_047})도 접수처럼 주문을 읽은 뒤 한다.
 */
public record OrderPartialCancellationQuoteCommand(long memberId, long orderId, List<OrderPartialCancellationCommand.Item> items) {

    public OrderPartialCancellationQuoteCommand {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }
}
