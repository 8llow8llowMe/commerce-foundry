package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderOverdueFulfillmentInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderOverdueFulfillmentInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentInternalUseCase;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentUseCase;
import jakarta.persistence.PersistenceException;
import java.time.Clock;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
public class OrderOverdueFulfillmentInternalFacade implements OrderOverdueFulfillmentInternalUseCase {

    private final OrderOverdueFulfillmentUseCase source;
    private final OrderOverdueFulfillmentInternalPresenter presenter;
    private final Clock clock;

    @Override
    public OrderOverdueFulfillmentInternalResponse read(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        var query = validatedQuery(fromInclusive, cutoffExclusive, limit);
        try {
            return presenter.toResponse(source.read(query));
        } catch (DataAccessException | TransactionException | PersistenceException exception) {
            throw new OrderException(OrderErrorCode.OVERDUE_FULFILLMENT_QUERY_UNAVAILABLE, exception);
        }
    }

    private OrderOverdueFulfillmentQuery validatedQuery(Instant fromInclusive, Instant cutoffExclusive, int limit) {
        OrderOverdueFulfillmentQuery query;
        try {
            query = new OrderOverdueFulfillmentQuery(fromInclusive, cutoffExclusive, limit);
        } catch (IllegalArgumentException exception) {
            throw new OrderException(OrderErrorCode.OVERDUE_FULFILLMENT_QUERY_INVALID, exception);
        }
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new OrderException(OrderErrorCode.OVERDUE_FULFILLMENT_QUERY_INVALID);
        }
        return query;
    }
}
