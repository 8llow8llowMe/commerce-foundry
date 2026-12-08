package com.commercefoundry.domainlayer.outboxobservation.application.service.processor;

import com.commercefoundry.domainlayer.outboxobservation.application.info.OutboxObservationInfo;
import com.commercefoundry.domainlayer.outboxobservation.application.port.out.OutboxObservationRepositoryPort;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OutboxObservationProcessor {

    private final OutboxObservationRepositoryPort repository;
    private final Clock clock;

    @Transactional(readOnly = true, timeout = 2)
    public OutboxObservationInfo observeReady() {
        // PostgreSQL 마이크로초 정밀도에 맞춘 동일한 시각을 조회와 응답에 쓴다.
        Instant observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var result = repository.observeReady(observedAt);
        return new OutboxObservationInfo(observedAt, result.readyUnpublishedCount(), result.oldestReadyAvailableAt());
    }
}
