package com.commercefoundry.domainlayer.notification.application.service;

import com.commercefoundry.domainlayer.notification.application.port.in.ManualRefundAlertUseCase;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertIoProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertStateProcessor;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertStateProcessor.Accepted;
import com.commercefoundry.domainlayer.notification.application.service.processor.ManualRefundAlertStateProcessor.FetchTiming;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertObservation;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
public class ManualRefundAlertFacade implements ManualRefundAlertUseCase {
    private final ManualRefundAlertIoProcessor io;
    private final ManualRefundAlertStateProcessor states;
    private final Clock clock;
    private final LongSupplier ticker;
    private final AtomicBoolean needsBaseline = new AtomicBoolean(true);

    public ManualRefundAlertFacade(ManualRefundAlertIoProcessor io, ManualRefundAlertStateProcessor states, Clock clock,
                                   @Qualifier("manualRefundAlertTicker") LongSupplier ticker) {
        this.io = io;
        this.states = states;
        this.clock = clock;
        this.ticker = ticker;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void observe() {
        try {
            io.runLocked(this::collect);
        } catch (RuntimeException ignored) {
            log.warn("manual_refund_alert_collection_failed reason=lock");
        }
    }

    private void collect() {
        List<Long> recipients;
        try {
            recipients = io.recipients();
        } catch (RuntimeException ignored) {
            log.warn("manual_refund_alert_collection_failed reason=recipient");
            return;
        }

        ManualRefundAlertObservation sample;
        FetchTiming timing;
        try {
            var before = clock.instant();
            long start = ticker.getAsLong();
            sample = io.read();
            timing = new FetchTiming(before, clock.instant(), start);
        } catch (RuntimeException ignored) {
            log.warn("manual_refund_alert_collection_failed reason=source");
            return;
        }

        Optional<Accepted> accepted;
        try {
            accepted = states.accept(sample, recipients, timing, needsBaseline.get());
        } catch (RuntimeException ignored) {
            log.warn("manual_refund_alert_collection_failed reason=storage");
            return;
        }

        if (accepted.isEmpty()) {
            return;
        }
        needsBaseline.set(false);
        var saved = accepted.get().notifications();
        if (!saved.isEmpty()) {
            try {
                io.enqueue(saved);
            } catch (RuntimeException ignored) {
                log.warn("manual_refund_alert_push_failed reason=postcommit");
            }
        }
    }
}
