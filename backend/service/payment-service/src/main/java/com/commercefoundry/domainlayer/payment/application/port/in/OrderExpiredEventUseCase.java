package com.commercefoundry.domainlayer.payment.application.port.in;

import com.commercefoundry.domainlayer.payment.application.command.OrderExpiredCommand;
import com.commercefoundry.domainlayer.payment.application.model.PaymentOrderExpiryOutcome;

/** 주문 만료 이벤트 리스너(기본 OFF 게이트 {@code payment.order-expiry.consumer.enabled})가 쓰는 결제 시도 정리 진입 계약 (#892). */
public interface OrderExpiredEventUseCase {

    PaymentOrderExpiryOutcome handle(OrderExpiredCommand command);
}
