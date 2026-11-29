package com.commercefoundry.domainlayer.notification.application.port.out;

/** 환불 기록 연속 실패 이상 알림 수집 락 (#727). 못 잡으면 아무것도 하지 않는다. */
public interface RefundRecordingAlertLockPort {

    void runLocked(Runnable action);
}
