package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimDecisionEntity;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimDecisionHistoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import jakarta.persistence.EntityManager;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ClaimDecisionHistoryAdapter implements ClaimDecisionHistoryPort {
    private final EntityManager entityManager;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Claim claim, Kind kind) {
        entityManager.persist(new ClaimDecisionEntity(claim, kind));
    }

    @Override
    public List<ClaimDecisionHistory> findByClaimId(long claimId) {
        return entityManager.createQuery("""
            select decision from ClaimDecisionEntity decision
            where decision.claimId = :claimId
            order by decision.id
            """, ClaimDecisionEntity.class).setParameter("claimId", claimId).getResultList()
            .stream().map(ClaimDecisionEntity::toHistory).toList();
    }
}
