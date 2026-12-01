package com.commercefoundry.domainlayer.order.adapter.in.scheduler;

import com.commercefoundry.domainlayer.order.application.exception.PaymentQueryException;
import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundReconciliationUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
@RequiredArgsConstructor
public class ManualRefundReconciliationScheduler {

    private final ManualRefundReconciliationUseCase useCase;

    @Scheduled(
        scheduler = "manualRefundReconciliationTaskScheduler",
        initialDelayString = "${order.manual-refund-reconciliation.interval:1m}",
        fixedDelayString = "${order.manual-refund-reconciliation.interval:1m}"
    )
    public void scan() {
        try {
            useCase.scanOnePage();
        } catch (PaymentQueryException exception) {
            log.warn("manual refund reconciliation source unavailable. reason={}", exception.getFailure());
        } catch (RuntimeException exception) {
            log.error("manual refund reconciliation page failed. type={}", exception.getClass().getSimpleName());
        }
    }
}
