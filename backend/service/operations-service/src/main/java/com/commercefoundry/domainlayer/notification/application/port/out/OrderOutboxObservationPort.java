package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.application.port.out.query.OutboxObservationQueryResult;

/** 주문 서비스의 outbox 사실을 읽는다. 호출 여부와 관측 판정은 소비자의 책임이다. */
public interface OrderOutboxObservationPort {
    OutboxObservationQueryResult observe();
}
