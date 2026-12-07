package com.commercefoundry.domainlayer.shipment.application.service;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentSupportStatusInternalResponse;
import com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter.ShipmentSupportStatusInternalPresenter;
import com.commercefoundry.domainlayer.shipment.application.port.in.ShipmentSupportStatusInternalUseCase;
import com.commercefoundry.domainlayer.shipment.application.service.processor.ShipmentQueryProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ShipmentSupportStatusInternalFacade implements ShipmentSupportStatusInternalUseCase {

    private final ShipmentQueryProcessor shipmentQueryProcessor;
    private final ShipmentSupportStatusInternalPresenter presenter;

    @Override
    public ShipmentSupportStatusInternalResponse getSupportStatus(long orderId, long memberId) {
        return shipmentQueryProcessor.findCustomerShipment(orderId, memberId).map(presenter::toResponse).orElse(null);
    }
}
