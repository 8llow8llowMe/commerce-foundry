package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundObservationRepository;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationAdminQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ManualRefundReconciliationAdminQueryAdapter implements ManualRefundReconciliationAdminQueryPort {
    private final ManualRefundObservationRepository repository;

    @Override
    public Page<Observation> findVisible(int page, int size) {
        return repository.findByVisibleTrue(PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "claimId")))
            .map(row -> new Observation(row.getClaimId(), row.getPaymentId(), row.getOrderId(), row.getReason(),
                row.getFirstObservedAt(), row.getLastObservedAt()));
    }
}
