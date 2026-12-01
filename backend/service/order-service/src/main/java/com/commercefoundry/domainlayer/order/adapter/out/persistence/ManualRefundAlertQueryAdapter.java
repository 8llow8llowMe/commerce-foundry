package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundObservationRepository;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundAlertQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ManualRefundAlertQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ManualRefundAlertQueryAdapter implements ManualRefundAlertQueryPort {

    private static final Set<ManualRefundObservationReason> REASONS = Set.of(
        ManualRefundObservationReason.PERMANENT_DIVERGENCE,
        ManualRefundObservationReason.RESTORATION_FAILED,
        ManualRefundObservationReason.ORDER_CLEANUP_FAILED
    );

    private final ManualRefundObservationRepository repository;

    @Override
    public List<ManualRefundAlertQueryResult> summarize() {
        return repository.summarizeVisibleAlerts(REASONS);
    }
}
