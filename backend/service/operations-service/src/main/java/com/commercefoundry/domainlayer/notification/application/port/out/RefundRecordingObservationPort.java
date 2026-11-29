package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.application.port.out.query.RefundRecordingObservationQueryResult;

/** order-service 환불 기록 연속 실패 관측 (#727). 실패는 {@code NOTIFICATION_055} 다. */
public interface RefundRecordingObservationPort {

    RefundRecordingObservationQueryResult observe();
}
