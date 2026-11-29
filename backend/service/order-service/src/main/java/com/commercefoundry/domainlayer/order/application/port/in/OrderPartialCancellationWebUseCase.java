package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationQuoteResponse;
import com.commercefoundry.domainlayer.order.adapter.in.web.dto.response.OrderPartialCancellationResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationQuoteCommand;

/**
 * 결제 후 고객 부분 취소 (#684, {@code order-flow-guide.md} §1-4 "접수" · "미리보기"). 회원은 컨트롤러가 JWT 주체에서만 꺼낸다 — 남의 주문은 없는 주문처럼 404 다.
 */
public interface OrderPartialCancellationWebUseCase {

    /**
     * 환불 미리보기 — 접수와 같은 판정(결제수단 확인 포함) · 같은 산식으로 환불 내역을 낸다. 아무것도 쓰지 않는다.
     *
     * @throws com.commercefoundry.domainlayer.order.application.exception.OrderException 판정 순서 · 코드는 {@code order-flow-guide.md} §1-4 "미리보기"
     */
    OrderPartialCancellationQuoteResponse quote(OrderPartialCancellationQuoteCommand command);

    /**
     * 본인 주문의 일부 항목 · 수량을 취소 접수하고 환불 · 재고 복원을 이어 간다. 같은 키 · 같은 본문이면 다시 돌리지 않고 이미 접수된 클레임을 지금 상태로 돌려준다.
     *
     * @throws com.commercefoundry.domainlayer.order.application.exception.OrderException 판정 순서 · 코드는 {@code order-flow-guide.md} §1-4 "접수"
     */
    Result request(OrderPartialCancellationCommand command);

    /** @param created 이번 요청이 접수했는가 — HTTP 201 · 200 선택에만 쓰고 응답 JSON 에는 싣지 않는다 */
    record Result(boolean created, OrderPartialCancellationResponse cancellation) {
    }
}
