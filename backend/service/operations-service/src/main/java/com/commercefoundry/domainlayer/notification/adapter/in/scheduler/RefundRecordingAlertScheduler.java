package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import com.commercefoundry.domainlayer.notification.application.port.in.RefundRecordingAlertSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 환불 기록 연속 실패 이상 알림 (#727). 기본 OFF — {@code REFUND_RECORDING_ALERT_ENABLED}. 실패는 상태를 보존하고 다음 주기에 다시 본다. */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("operations.notifications.refund-recording-alert.enabled")
public class RefundRecordingAlertScheduler {

    private final RefundRecordingAlertSchedulerUseCase useCase;

    @Scheduled(scheduler = "refundRecordingAlertTaskScheduler",
        initialDelayString = "${operations.notifications.refund-recording-alert.initial-delay:1m}",
        fixedDelayString = "${operations.notifications.refund-recording-alert.fixed-delay:1m}")
    public void observe() {
        try {
            useCase.observe();
        } catch (RuntimeException ignored) {
            log.warn("Refund recording observation unavailable; incident state preserved");
        }
    }
}
