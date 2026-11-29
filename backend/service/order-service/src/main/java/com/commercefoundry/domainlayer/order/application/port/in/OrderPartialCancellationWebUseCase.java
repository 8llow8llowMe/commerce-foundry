package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.OrderPartialCancellationCommand;
import com.commercefoundry.domainlayer.order.application.info.OrderPartialCancellationInfo;

/**
 * 결제 후 고객 부분 취소 (#684, {@code order-flow-guide.md} §1-4). 고객 진입(컨트롤러 · 요청 DTO · Presenter)은 PR-4b 가 이 UseCase 에 붙인다.
 */
public interface OrderPartialCancellationWebUseCase {

    /**
     * 본인 주문의 일부 항목 · 수량을 취소 접수하고 환불 · 재고 복원을 이어 간다. 같은 키 · 같은 본문이면 다시 돌리지 않고 이미 접수된 클레임을 돌려준다.
     *
     * @throws com.commercefoundry.domainlayer.order.application.exception.OrderException 판정 순서 · 코드는 {@code order-flow-guide.md} §1-4 "접수"
     */
    OrderPartialCancellationInfo requestPartialCancellation(OrderPartialCancellationCommand command);
}
