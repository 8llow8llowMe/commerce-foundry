package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ManualRefundAlertObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.ManualRefundAlertObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundAlertObservationInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundAlertObservationProcessor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ManualRefundAlertObservationInternalFacade implements ManualRefundAlertObservationInternalUseCase {

    private final ManualRefundAlertObservationProcessor processor;
    private final ManualRefundAlertObservationInternalPresenter presenter;

    @Override
    public ManualRefundAlertObservationInternalResponse observe() {
        try {
            return presenter.toResponse(processor.observe());
        } catch (DataAccessException | TransactionException exception) {
            var errorCode = OrderErrorCode.MANUAL_REFUND_OBSERVATION_UNAVAILABLE;
            log.warn("manual refund alert observation failed. code={}, causeType={}", errorCode.getCode(), exception.getClass().getSimpleName());
            throw new OrderException(errorCode);
        }
    }
}
