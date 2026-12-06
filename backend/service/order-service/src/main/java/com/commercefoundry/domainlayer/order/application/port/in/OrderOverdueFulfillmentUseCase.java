package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.info.OrderOverdueFulfillmentInfo;

/** 주문 서비스가 보유한 현재 출고 상태와 원승인 시각을 커밋된 데이터의 단일 스냅샷에서 읽는 포트. */
public interface OrderOverdueFulfillmentUseCase {

    OrderOverdueFulfillmentInfo read(OrderOverdueFulfillmentQuery query);
}
