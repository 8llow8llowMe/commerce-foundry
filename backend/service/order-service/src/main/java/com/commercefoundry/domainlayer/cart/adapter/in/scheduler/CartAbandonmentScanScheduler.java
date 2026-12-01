package com.commercefoundry.domainlayer.cart.adapter.in.scheduler;

import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentScanSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
@RequiredArgsConstructor
public class CartAbandonmentScanScheduler {

    private final CartAbandonmentScanSchedulerUseCase useCase;

    @Scheduled(
        scheduler = "cartAbandonmentTaskScheduler",
        initialDelayString = "${order.cart-abandonment-scan.interval:1m}",
        fixedDelayString = "${order.cart-abandonment-scan.interval:1m}"
    )
    public void scan() {
        try {
            useCase.scanOnePage();
        } catch (RuntimeException failure) {
            log.warn("cart abandonment page failed. type={}", failure.getClass().getSimpleName());
        }
    }
}
