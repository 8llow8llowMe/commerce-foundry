package com.commercefoundry.domainlayer.order.adapter.out.persistence;

import com.commercefoundry.domainlayer.order.adapter.out.persistence.entity.ClaimDecisionEntity;
import com.commercefoundry.domainlayer.order.application.port.out.ClaimDecisionHistoryPort;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory.Kind;
import com.commercefoundry.domainlayer.order.domain.model.ClaimDecisionHistory;
import jakarta.persistence.EntityManager;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ClaimDecisionHistoryAdapter implements ClaimDecisionHistoryPort {
    private final EntityManager entityManager;

    /** {@code persist} · {@code flush} 는 리포지토리 프록시를 거치지 않아 번역이 보장되지 않는다 — 제약 위반은 포트 계약대로 여기서 Spring 예외로 바꾼다. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Claim claim, Kind kind) {
        try {
            entityManager.persist(new ClaimDecisionEntity(claim, kind));
            entityManager.flush();
        } catch (ConstraintViolationException exception) {
            throw new DataIntegrityViolationException("클레임 결정 이력 제약 위반", exception);
        }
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
