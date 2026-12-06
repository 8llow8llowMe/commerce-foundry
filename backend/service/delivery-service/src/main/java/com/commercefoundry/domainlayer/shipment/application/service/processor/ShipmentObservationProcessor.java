package com.commercefoundry.domainlayer.shipment.application.service.processor;

import com.commercefoundry.domainlayer.shipment.application.info.ShipmentObservationInfo;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentObservationQueryPort;
import com.commercefoundry.domainlayer.shipment.application.port.out.ShipmentObservationQueryPort.ShipmentObservationQueryResult;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ShipmentObservationProcessor {

    private final ShipmentObservationQueryPort queryPort;

    @Transactional(readOnly = true, timeout = 5)
    public List<ShipmentObservationInfo> observe(List<Long> ids) {
        var orderIds = ids.stream().distinct().toList();
        var byOrderId = queryPort.findByOrderIds(orderIds).stream()
            .collect(Collectors.toMap(ShipmentObservationQueryResult::orderId, Function.identity()));
        return orderIds.stream()
            .map(byOrderId::get)
            .filter(Objects::nonNull)
            .map(row -> new ShipmentObservationInfo(row.orderId(), row.shippedAt(), row.orderSynced()))
            .toList();
    }
}
