package com.commercefoundry.domainlayer.order.application.port.out.query;

import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import java.time.Instant;

public record ManualRefundAlertQueryResult(long scanGeneration, ManualRefundObservationReason reason, long count, Instant oldestAt) {
}
