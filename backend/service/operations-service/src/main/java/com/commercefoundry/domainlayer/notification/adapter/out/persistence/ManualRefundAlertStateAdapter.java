package com.commercefoundry.domainlayer.notification.adapter.out.persistence;

import com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity.ManualRefundAlertStateEntity;
import com.commercefoundry.domainlayer.notification.application.port.out.ManualRefundAlertStatePort;
import com.commercefoundry.domainlayer.notification.domain.model.ManualRefundAlertPolicy.State;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ManualRefundAlertStateAdapter implements ManualRefundAlertStatePort {
    private final EntityManager entityManager;

    @Override
    public Optional<State> findLocked() {
        var row = entityManager.find(ManualRefundAlertStateEntity.class, ManualRefundAlertStateEntity.ID,
            LockModeType.PESSIMISTIC_WRITE, Map.of("jakarta.persistence.lock.timeout", 0));
        return Optional.ofNullable(row).map(ManualRefundAlertStateEntity::toDomain);
    }

    @Override
    public void insertInitial(State state) {
        // 첫 실행 경합에서 패자의 표본은 PK 제약으로 롤백한다.
        entityManager.persist(new ManualRefundAlertStateEntity(state));
    }

    @Override
    public void updateLocked(State state) {
        var row = entityManager.find(ManualRefundAlertStateEntity.class, ManualRefundAlertStateEntity.ID);
        if (row == null || entityManager.getLockMode(row) != LockModeType.PESSIMISTIC_WRITE) {
            throw new IllegalStateException("Manual refund alert state is not locked");
        }
        row.accept(state);
    }
}
