package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.HighValueOrderReviewInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.HighValueOrderReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewUseCase;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 입력 범위를 원천 조회 전에 400 {@code ORDER_084} 로 막고, 조회 · 트랜잭션 실패를 정상 빈 결과와 구분되는 503 {@code ORDER_085} 로 낸다.
 * 원인 메시지는 응답에 싣지 않고, 로그는 도메인 핸들러가 코드와 원인 예외 타입만 남긴다.
 */
@Service
@RequiredArgsConstructor
public class HighValueOrderReviewInternalFacade implements HighValueOrderReviewInternalUseCase {

    private final HighValueOrderReviewUseCase source;
    private final HighValueOrderReviewInternalPresenter presenter;
    private final Clock clock;

    @Override
    public HighValueOrderReviewInternalResponse read(
        Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
    ) {
        var query = validatedQuery(fromInclusive, cutoffExclusive, minKrwAmount, minUsdAmount, afterOrderId, limit);
        try {
            return presenter.toResponse(source.read(query));
        } catch (DataAccessException | TransactionException | PersistenceException exception) {
            throw new OrderException(OrderErrorCode.HIGH_VALUE_ORDER_REVIEW_QUERY_UNAVAILABLE, exception);
        }
    }

    private HighValueOrderReviewQuery validatedQuery(
        Instant fromInclusive, Instant cutoffExclusive, long minKrwAmount, long minUsdAmount, long afterOrderId, int limit
    ) {
        HighValueOrderReviewQuery query;
        try {
            query = new HighValueOrderReviewQuery(fromInclusive, cutoffExclusive, minKrwAmount, minUsdAmount, afterOrderId, limit);
        } catch (IllegalArgumentException exception) {
            throw new OrderException(OrderErrorCode.HIGH_VALUE_ORDER_REVIEW_QUERY_INVALID, exception);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new OrderException(OrderErrorCode.HIGH_VALUE_ORDER_REVIEW_QUERY_INVALID);
        }
        return query;
    }
}
