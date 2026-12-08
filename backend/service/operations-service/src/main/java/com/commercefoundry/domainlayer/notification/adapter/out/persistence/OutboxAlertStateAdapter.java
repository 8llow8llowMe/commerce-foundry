package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.OutboxAlertStateEntity;
import com.commercefoundry.domainlayer.notification.adapter.out.persistence.repository.OutboxAlertStateRepository;
import com.commercefoundry.domainlayer.notification.application.port.out.OutboxAlertStatePort;
import com.commercefoundry.domainlayer.notification.domain.model.OutboxAlertState;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OutboxAlertStateAdapter implements OutboxAlertStatePort {
    private static final Set<String> SOURCES = Set.of(PAYMENT, RESTORE_AGING, RESTORE_HELD, REFUND_RECORDING, ORDER);
    private final OutboxAlertStateRepository repository;

    @Override
    public Optional<OutboxAlertState> findLocked(String source) {
        return repository.findLocked(allowed(source)).map(OutboxAlertStateEntity::toDomain);
    }

    @Override
    public void save(String source, OutboxAlertState state, boolean firstObservation) {
        if (firstObservation) {
            // A competing first INSERT aborts the whole transaction; never recover in this transaction.
            repository.saveAndFlush(new OutboxAlertStateEntity(allowed(source), state));
        } else {
            repository.findById(allowed(source)).orElseThrow().accept(state);
            repository.flush();
        }
    }

    private static String allowed(String source) {
        if (!SOURCES.contains(source)) {
            throw new IllegalArgumentException("Unknown observation source");
        }
        return source;
    }
}
