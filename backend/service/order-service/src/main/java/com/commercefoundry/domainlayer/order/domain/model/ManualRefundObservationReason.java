package com.commercefoundry.domainlayer.order.domain.model;

public enum ManualRefundObservationReason {
    CORRELATION_ERROR,
    PERMANENT_DIVERGENCE,
    RESTORATION_FAILED,
    ORDER_CLEANUP_FAILED,
    PENDING
}
