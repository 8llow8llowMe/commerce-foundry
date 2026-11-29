package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.PaymentRestorationAlertSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentRestorationAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.PaymentRestorationObservationProcessor;
import java.time.Clock;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/** 결제 반영 재고 복원 이상 알림 (#808). 수신자 → order 관측을 락 안 · DB 트랜잭션 밖에서 읽고, 판정 · 저장만 트랜잭션이다. */
@Service
public class PaymentRestorationAlertSchedulerFacade implements PaymentRestorationAlertSchedulerUseCase {
    private final PaymentRestorationObservationProcessor observations;
    private final PaymentRestorationAlertStateProcessor states;
    private final Clock clock;
    private final LongSupplier ticker;

    public PaymentRestorationAlertSchedulerFacade(PaymentRestorationObservationProcessor observations, PaymentRestorationAlertStateProcessor states,
                                                 Clock clock, @Qualifier("paymentRestorationAlertTicker") LongSupplier ticker) {
        this.observations = observations;
        this.states = states;
        this.clock = clock;
        this.ticker = ticker;
    }

    @Override
    public void observe() {
        observations.runLocked(() -> {
            var recipients = observations.recipients();
            var before = clock.instant();
            long started = ticker.getAsLong();
            var sample = observations.observe();
            var after = clock.instant();
            states.accept(sample, recipients, before, after, started);
        });
    }
}
