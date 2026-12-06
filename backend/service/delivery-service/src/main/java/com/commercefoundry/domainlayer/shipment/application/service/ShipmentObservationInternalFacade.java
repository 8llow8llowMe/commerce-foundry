package com.commercefoundry.domainlayer.shipment.application.service;

import com.commercefoundry.domainlayer.shipment.adapter.in.internal.dto.response.ShipmentObservationInternalResponse;
import com.commercefoundry.domainlayer.shipment.adapter.in.internal.presenter.ShipmentObservationInternalPresenter;
import com.commercefoundry.domainlayer.shipment.application.exception.ShipmentErrorCode;
import com.commercefoundry.domainlayer.shipment.application.exception.ShipmentException;
import com.commercefoundry.domainlayer.shipment.application.port.in.ShipmentObservationInternalUseCase;
import com.commercefoundry.domainlayer.shipment.application.service.processor.ShipmentObservationProcessor;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
@RequiredArgsConstructor
public class ShipmentObservationInternalFacade implements ShipmentObservationInternalUseCase {

    private final ShipmentObservationProcessor processor;
    private final ShipmentObservationInternalPresenter presenter;

    @Override
    public ShipmentObservationInternalResponse observe(List<Long> ids) {
        try {
            return presenter.toResponse(processor.observe(ids));
        } catch (DataAccessException | TransactionException exception) {
            throw new ShipmentException(ShipmentErrorCode.OBSERVATION_UNAVAILABLE, exception);
        }
    }
}
