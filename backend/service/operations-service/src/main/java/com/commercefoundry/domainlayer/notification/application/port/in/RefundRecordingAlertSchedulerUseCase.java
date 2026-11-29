package com.commercefoundry.domainlayer.notification.application.port.in;

/** 환불 기록 연속 실패 이상 알림 한 번 수집 (#727). */
public interface RefundRecordingAlertSchedulerUseCase {

    void observe();
}
