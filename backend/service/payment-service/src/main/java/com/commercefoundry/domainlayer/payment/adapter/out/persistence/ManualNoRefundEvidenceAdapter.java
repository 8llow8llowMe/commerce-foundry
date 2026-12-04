package com.commercefoundry.domainlayer.payment.adapter.out.persistence;

import com.commercefoundry.domainlayer.payment.adapter.out.persistence.entity.ManualNoRefundEvidenceEntity;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentErrorCode;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentException;
import com.commercefoundry.domainlayer.payment.application.port.out.ManualNoRefundEvidenceStore;
import com.commercefoundry.domainlayer.payment.domain.model.ManualNoRefundEvidence;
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
public class ManualNoRefundEvidenceAdapter implements ManualNoRefundEvidenceStore {
    private final EntityManager entityManager;

    @Override
    public Optional<ManualNoRefundEvidence> find(long claimId) {
        return Optional.ofNullable(entityManager.find(ManualNoRefundEvidenceEntity.class, claimId))
            .map(ManualNoRefundEvidenceEntity::toDomain);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(ManualNoRefundEvidence evidence) {
        try {
            entityManager.persist(new ManualNoRefundEvidenceEntity(evidence));
            entityManager.flush();
        } catch (ConstraintViolationException failure) {
            // 확인 메모를 담은 원본 SQL 예외는 서비스 경계로 전달하지 않는다.
            if ("23505".equals(failure.getSQLState())) {
                throw new PaymentException(PaymentErrorCode.PAYMENT_REQUEST_CONFLICT);
            }
            throw new DataIntegrityViolationException("Manual no-refund evidence constraint violated");
        }
    }
}
