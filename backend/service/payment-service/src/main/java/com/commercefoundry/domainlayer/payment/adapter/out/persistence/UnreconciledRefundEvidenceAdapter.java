package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.UnreconciledRefundEvidenceEntity;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.out.UnreconciledRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class UnreconciledRefundEvidenceAdapter implements UnreconciledRefundEvidenceStore {
    private final EntityManager entityManager;

    @Override
    public Optional<UnreconciledRefundEvidence> find(long claimId) {
        return Optional.ofNullable(entityManager.find(UnreconciledRefundEvidenceEntity.class, claimId))
            .map(UnreconciledRefundEvidenceEntity::toDomain);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(UnreconciledRefundEvidence evidence) {
        try {
            entityManager.persist(new UnreconciledRefundEvidenceEntity(evidence));
            entityManager.flush();
        } catch (ConstraintViolationException failure) {
            // 사유 · 확인번호를 담은 원본 SQL 예외는 원인으로도 넘기지 않는다.
            if ("23505".equals(failure.getSQLState())) {
                throw new PaymentException(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT);
            }
            throw new DataIntegrityViolationException("Unreconciled refund evidence constraint violated");
        }
    }
}
