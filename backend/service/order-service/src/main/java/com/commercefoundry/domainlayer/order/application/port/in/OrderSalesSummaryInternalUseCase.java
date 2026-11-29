package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;

/** 리포트용 주문 매출 집계 (#220) — operations-service 가 일별 매출 요약을 쌓으려고 읽는다. */
public interface OrderSalesSummaryInternalUseCase {

    OrderSalesSummaryInternalResponse summarize(OrderSalesSummaryCommand command);
}
