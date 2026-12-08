package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderContributionSourceInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderContributionSourceInternalPresenter;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery;
import com.commercefoundry.domainlayer.order.application.command.OrderContributionSourceQuery;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.OrderContributionSourceInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderContributionSourceProcessor;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderContributionSourceInternalFacade implements OrderContributionSourceInternalUseCase {

    private final OrderContributionSourceProcessor processor;
    private final OrderContributionSourceInternalPresenter presenter;

    @Override
    public OrderContributionSourceInternalResponse read(OrderContributionSourceQuery query) {
        return readSource(() -> presenter.toResponse(processor.read(query)));
    }

    @Override
    public OrderContributionObservationInternalResponse observe(OrderContributionObservationQuery query) {
        return readSource(() -> presenter.toResponse(processor.observe(query)));
    }

    private static <T> T readSource(Supplier<T> read) {
        try {
            return read.get();
        } catch (DataAccessException | TransactionException exception) {
            log.warn("order contribution source query failed. causeType={}", exception.getClass().getSimpleName());
            throw new OrderException(OrderErrorCode.CONTRIBUTION_SOURCE_UNAVAILABLE);
        }
    }
}
