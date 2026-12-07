package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.OrderSupportShipmentStatusInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.OrderSupportShipmentStatusInternalPresenter;
import com.commercefoundry.domainlayer.order.application.port.in.OrderSupportShipmentStatusInternalUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.OrderSupportShipmentStatusProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderSupportShipmentStatusInternalFacade implements OrderSupportShipmentStatusInternalUseCase {

    private final OrderSupportShipmentStatusProcessor processor;
    private final OrderSupportShipmentStatusInternalPresenter presenter;

    @Override
    @Transactional(readOnly = true, timeout = 5)
    public OrderSupportShipmentStatusInternalResponse getStatus(long orderId, long memberId) {
        return processor.findStatus(orderId, memberId).map(presenter::toResponse).orElse(null);
    }
}
