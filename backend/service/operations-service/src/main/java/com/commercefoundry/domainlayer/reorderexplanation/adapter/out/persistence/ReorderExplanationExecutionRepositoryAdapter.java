package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationExecutionEntity;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity.StorageKey;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ReorderExplanationExecutionRepositoryAdapter implements ReorderExplanationExecutionPort {

    private static final String EXECUTION_PRIMARY_KEY = "reorder_explanation_execution_pkey";

    private final EntityManager entityManager;

    @Override
    public Optional<ReorderExplanationExecution> find(Key key) {
        return Optional.ofNullable(entityManager.find(ReorderExplanationExecutionEntity.class, new StorageKey(key)))
            .map(ReorderExplanationExecutionEntity::toDomain);
    }

    @Override
    public void insert(ReorderExplanationExecution execution) {
        try {
            entityManager.persist(new ReorderExplanationExecutionEntity(execution));
            entityManager.flush();
        } catch (RuntimeException exception) {
            if (ConstraintViolations.violates(exception, EXECUTION_PRIMARY_KEY)) {
                throw new DuplicateKey();
            }
            throw exception;
        }
    }

    @Override
    public boolean complete(Key key, long jobId, UUID token, Result result) {
        var existing = entityManager.find(ReorderExplanationExecutionEntity.class, new StorageKey(key), LockModeType.PESSIMISTIC_WRITE);
        return existing != null && existing.complete(jobId, token, result);
    }
}
