package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import com.commercefoundry.domainlayer.notification.application.port.in.PaymentRestorationAlertSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 결제 반영 재고 복원 이상 알림 (#808). 기본 OFF — {@code ORDER_RESTORATION_ALERT_ENABLED}. 실패는 상태를 보존하고 다음 주기에 다시 본다. */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("operations.notifications.payment-restoration-alert.enabled")
public class PaymentRestorationAlertScheduler {
    private final PaymentRestorationAlertSchedulerUseCase useCase;

    @Scheduled(scheduler = "paymentRestorationAlertTaskScheduler",
        initialDelayString = "${operations.notifications.payment-restoration-alert.initial-delay:1m}",
        fixedDelayString = "${operations.notifications.payment-restoration-alert.fixed-delay:1m}")
    public void observe() {
        try {
            useCase.observe();
        } catch (RuntimeException ignored) {
            log.warn("Payment restoration observation unavailable; incident state preserved");
        }
    }
}
