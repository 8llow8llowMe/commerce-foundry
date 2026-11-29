package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimRefundRecordingFailureEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ClaimRefundRecordingFailureRepository;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimRefundRecordingFailurePort;
import com.commercefoundry.domainlayer.order.application.port.out.query.ClaimRefundRecordingObservationQueryResult;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ClaimRefundRecordingFailureAdapter implements ClaimRefundRecordingFailurePort {

    private final ClaimRefundRecordingFailureRepository repository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int recordFailure(long claimId, Instant failedAt) {
        // PostgreSQL timestamp 정밀도(마이크로초)로 맞춰 저장 전후 값이 같게 한다.
        Instant at = failedAt.truncatedTo(ChronoUnit.MICROS);
        return repository.findForUpdate(claimId)
            .map(existing -> existing.increment(at))
            .orElseGet(() -> repository.save(ClaimRefundRecordingFailureEntity.builder()
                .claimId(claimId).consecutiveCount(1).firstFailedAt(at).lastFailedAt(at).build()).getConsecutiveCount());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void clear(long claimId) {
        repository.deleteByClaim(claimId);
    }

    @Override
    public ClaimRefundRecordingObservationQueryResult observe(int threshold, Instant observedAt) {
        ClaimRefundRecordingFailureRepository.ObservationRow row = repository.observe(threshold, observedAt);
        return new ClaimRefundRecordingObservationQueryResult(row.getStuckCount(), row.getOldestFirstFailedAt());
    }
}
