package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSalesSummaryInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderSalesSummaryInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderSalesSummaryCommand;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.OrderSalesSummaryInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSalesSummaryProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 리포트용 주문 매출 집계 (#220). 트랜잭션은 Processor 에 있다 — 한 스냅숏(REPEATABLE_READ)으로 네 질의를 읽는다.
 * DB 조회 · 트랜잭션 실패는 503 {@code ORDER_059} 로 바꾼다 — 집계 불가를 0 원으로 보이지 않게. 원인 메시지는 남기지 않고 예외 타입만 남긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderSalesSummaryInternalFacade implements OrderSalesSummaryInternalUseCase {

    private final OrderSalesSummaryProcessor processor;
    private final OrderSalesSummaryInternalPresenter presenter;

    @Override
    public OrderSalesSummaryInternalResponse summarize(OrderSalesSummaryCommand command) {
        // 트랜잭션 밖에서 감싸 Processor 프록시의 시작 · 커밋 실패(시간 초과 포함)도 같은 오류로 바꾼다.
        try {
            return presenter.toResponse(processor.summarize(command));
        } catch (DataAccessException | TransactionException exception) {
            OrderErrorCode errorCode = OrderErrorCode.SALES_SUMMARY_UNAVAILABLE;
            log.warn("order sales summary failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new OrderException(errorCode);
        }
    }
}
