package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import com.commercefoundry.domainlayer.notification.application.port.in.ManualRefundAlertUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty("operations.notifications.manual-refund-alert.enabled")
public class ManualRefundAlertScheduler {
    private final ManualRefundAlertUseCase useCase;

    @Scheduled(scheduler = "manualRefundAlertTaskScheduler",
        initialDelayString = "${operations.notifications.manual-refund-alert.initial-delay:1m}",
        fixedDelayString = "1m")
    public void observe() {
        useCase.observe();
    }
}
