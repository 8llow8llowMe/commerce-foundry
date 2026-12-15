package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.UnresolvedReturnReviewInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.UnresolvedReturnReviewInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewUseCase;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** 입력 범위를 원천 조회 전에 400 으로 막고, 조회 · 트랜잭션 실패를 정상 빈 결과와 구분되는 503 으로 낸다. */
@Service
@RequiredArgsConstructor
public class UnresolvedReturnReviewInternalFacade implements UnresolvedReturnReviewInternalUseCase {

    private final UnresolvedReturnReviewUseCase source;
    private final UnresolvedReturnReviewInternalPresenter presenter;
    private final Clock clock;

    @Override
    public UnresolvedReturnReviewInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        var query = validatedQuery(fromInclusive, cutoffExclusive, limit);
        try {
            return presenter.toResponse(source.read(query));
        } catch (DataAccessException | TransactionException | PersistenceException exception) {
            throw new OrderException(OrderErrorCode.UNRESOLVED_RETURN_REVIEW_QUERY_UNAVAILABLE, exception);
        }
    }

    private UnresolvedReturnReviewQuery validatedQuery(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        UnresolvedReturnReviewQuery query;
        try {
            query = new UnresolvedReturnReviewQuery(fromInclusive, cutoffExclusive, limit);
        } catch (IllegalArgumentException exception) {
            throw new OrderException(OrderErrorCode.UNRESOLVED_RETURN_REVIEW_QUERY_INVALID, exception);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new OrderException(OrderErrorCode.UNRESOLVED_RETURN_REVIEW_QUERY_INVALID);
        }
        return query;
    }
}
