package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.custom.OrderSalesSummaryCustomRepository;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.OrderSalesSummaryQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesClaimCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesGroupQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesProductQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.OrderSalesRefundQueryResult;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/** 리포트용 주문 매출 집계 (#220) — QueryDSL 집계를 쓰기 저장소 구성과 분리한다. 합계가 long 범위를 넘으면 부분 결과 없이 500 {@code ORDER_060} 이다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderSalesSummaryQueryAdapter implements OrderSalesSummaryQueryPort {

    private final OrderSalesSummaryCustomRepository repository;

    @Override
    public List<OrderSalesGroupQueryResult> findPaidOrderGroups(Instant from, Instant to) {
        return exact(() -> repository.findPaidOrderGroups(from, to));
    }

    @Override
    public List<OrderSalesRefundQueryResult> findRecordedRefunds(Instant from, Instant to) {
        return exact(() -> repository.findRecordedRefunds(from, to));
    }

    @Override
    public List<OrderSalesClaimCountQueryResult> findClaimOrderCounts(Instant from, Instant to) {
        return exact(() -> repository.findClaimOrderCounts(from, to));
    }

    @Override
    public List<OrderSalesProductQueryResult> findProducts(Instant from, Instant to, CurrencyCode currency, int limit) {
        return exact(() -> repository.findProducts(from, to, currency, limit));
    }

    private static <T> T exact(Supplier<T> query) {
        try {
            return query.get();
        } catch (ArithmeticException exception) {
            OrderErrorCode errorCode = OrderErrorCode.SALES_SUMMARY_INCONSISTENT;
            log.warn("order sales summary overflow. code={}", errorCode.getCode());
            throw new OrderException(errorCode, exception);
        }
    }
}
