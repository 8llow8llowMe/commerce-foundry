package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.ClaimRefundRecordingObservationInternalResponse;

/** 환불 기록 연속 실패 관측 (#727) — operations-service 의 이상 알림 폴링이 읽는다. */
public interface ClaimRefundRecordingObservationInternalUseCase {

    ClaimRefundRecordingObservationInternalResponse observe();
}
