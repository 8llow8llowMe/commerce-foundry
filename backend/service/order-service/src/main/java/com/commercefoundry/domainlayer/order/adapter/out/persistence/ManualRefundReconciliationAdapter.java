package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ManualRefundObservationEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ManualRefundScanCursorEntity;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundObservationRepository;
import com.commercefoundry.domainlayer.order.adapter.out.persistence.repository.ManualRefundScanCursorRepository;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationStore;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservation.Decision;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundScanCursor;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ManualRefundReconciliationAdapter implements ManualRefundReconciliationStore {

    private static final short CURSOR_ID = 1;
    private final ManualRefundScanCursorRepository cursors;
    private final ManualRefundObservationRepository observations;
    private final EntityManager entityManager;

    @Override
    public ManualRefundScanCursor cursor() {
        return cursors.findById(CURSOR_ID).map(ManualRefundScanCursorEntity::toDomain).orElseGet(ManualRefundScanCursor::initial);
    }

    @Override
    public boolean advance(ManualRefundScanCursor expected, ManualRefundScanCursor next) {
        var current = cursors.lock(CURSOR_ID).orElse(null);
        if (current == null) {
            if (!expected.equals(ManualRefundScanCursor.initial())) {
                return false;
            }
            // 최초 두 실행이 경합하면 PK 충돌을 흡수하지 않는다. 패자 트랜잭션은 페이지 전체를 롤백한다.
            entityManager.persist(ManualRefundScanCursorEntity.from(CURSOR_ID, next));
            return true;
        }
        if (!current.toDomain().equals(expected)) {
            return false;
        }
        current.advance(next);
        return true;
    }

    @Override
    public List<ClaimFact> findClaims(Set<Long> claimIds) {
        return entityManager.createQuery("""
            select c.id, c.orderId, c.paymentId, c.type, c.status, c.failureCode
            from ClaimEntity c where c.id in :claimIds
            """, ClaimFact.class).setParameter("claimIds", claimIds).getResultList();
    }

    @Override
    public Set<Long> findOrderIds(Set<Long> orderIds) {
        if (orderIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(entityManager.createQuery("select o.id from OrderEntity o where o.id in :orderIds", Long.class)
            .setParameter("orderIds", orderIds).getResultList());
    }

    @Override
    public void observe(List<Decision> decisions, Instant now, Duration grace) {
        var current = observations.findAllById(decisions.stream().map(Decision::claimId).toList()).stream()
            .collect(Collectors.toMap(ManualRefundObservationEntity::getClaimId, Function.identity()));
        for (Decision decision : decisions) {
            var entity = current.get(decision.claimId());
            if (decision.reason() == null) {
                if (entity != null && entity.toDomain().resolvedBy(decision)) {
                    entityManager.remove(entity);
                }
            } else if (entity == null) {
                entityManager.persist(ManualRefundObservationEntity.from(ManualRefundObservation.first(decision, now)));
            } else {
                entity.observe(entity.toDomain().observe(decision, now, grace));
            }
        }
    }
}
