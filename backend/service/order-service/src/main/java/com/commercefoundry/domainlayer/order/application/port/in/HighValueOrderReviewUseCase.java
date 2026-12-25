package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo;

/** 주문 생성 시각 범위에서 결제 금액이 통화별 하한 이상인 출고 전 주문을 읽는다. */
public interface HighValueOrderReviewUseCase {

    HighValueOrderReviewInfo read(HighValueOrderReviewQuery query);
}
