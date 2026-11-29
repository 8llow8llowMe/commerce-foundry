package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.RefundRecordingAlertSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.RefundRecordingAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.RefundRecordingObservationProcessor;
import java.time.Clock;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

/** 환불 기록 연속 실패 이상 알림 (#727). 수신자 → order 관측을 락 안 · DB 트랜잭션 밖에서 읽고, 판정 · 저장만 트랜잭션이다. */
@Service
public class RefundRecordingAlertSchedulerFacade implements RefundRecordingAlertSchedulerUseCase {

    private final RefundRecordingObservationProcessor observations;
    private final RefundRecordingAlertStateProcessor states;
    private final Clock clock;
    private final LongSupplier ticker;

    public RefundRecordingAlertSchedulerFacade(RefundRecordingObservationProcessor observations, RefundRecordingAlertStateProcessor states, Clock clock,
                                               @Qualifier("refundRecordingAlertTicker") LongSupplier ticker) {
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
