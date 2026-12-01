package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundAlertObservationInfo;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundAlertObservationInfo.Bucket;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundAlertQueryPort;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ManualRefundAlertObservationProcessor {

    private static final Bucket EMPTY = new Bucket(0, null);

    private final ManualRefundAlertQueryPort queryPort;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = 2)
    public ManualRefundAlertObservationInfo observe() {
        var rows = queryPort.summarize();
        if (rows.isEmpty()) {
            throw unavailable();
        }
        var observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long generation = rows.getFirst().scanGeneration();
        if (generation <= 0 || rows.size() > 3) {
            throw unavailable();
        }

        var buckets = new EnumMap<ManualRefundObservationReason, Bucket>(ManualRefundObservationReason.class);
        for (var row : rows) {
            if (row.scanGeneration() != generation) {
                throw unavailable();
            }
            var reason = row.reason();
            if (reason == null) {
                if (rows.size() != 1 || row.count() != 0 || row.oldestAt() != null) {
                    throw unavailable();
                }
                break;
            }
            if (reason == ManualRefundObservationReason.PENDING || reason == ManualRefundObservationReason.CORRELATION_ERROR
                || row.count() <= 0 || row.oldestAt() == null || row.oldestAt().isAfter(observedAt)
                || buckets.putIfAbsent(reason, new Bucket(row.count(), row.oldestAt())) != null) {
                throw unavailable();
            }
        }

        return new ManualRefundAlertObservationInfo(observedAt, generation,
            buckets.getOrDefault(ManualRefundObservationReason.PERMANENT_DIVERGENCE, EMPTY),
            buckets.getOrDefault(ManualRefundObservationReason.RESTORATION_FAILED, EMPTY),
            buckets.getOrDefault(ManualRefundObservationReason.ORDER_CLEANUP_FAILED, EMPTY));
    }

    private static OrderException unavailable() {
        return new OrderException(OrderErrorCode.MANUAL_REFUND_OBSERVATION_UNAVAILABLE);
    }
}
