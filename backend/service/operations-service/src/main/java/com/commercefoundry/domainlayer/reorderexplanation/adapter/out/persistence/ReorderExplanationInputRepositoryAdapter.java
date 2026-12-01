package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity.StorageKey;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ReorderExplanationInputRepositoryAdapter implements ReorderExplanationInputPort {

    private static final String INPUT_PRIMARY_KEY = "reorder_explanation_input_pkey";

    private final EntityManager entityManager;

    @Override
    public Optional<ReorderExplanationInput> find(ReorderExplanationInput.Key key) {
        return Optional.ofNullable(entityManager.find(ReorderExplanationInputEntity.class, new StorageKey(key)))
            .map(ReorderExplanationInputEntity::toDomain);
    }

    @Override
    public void insert(ReorderExplanationInput input) {
        try {
            entityManager.persist(new ReorderExplanationInputEntity(input));
            entityManager.flush();
        } catch (RuntimeException exception) {
            if (ConstraintViolations.violates(exception, INPUT_PRIMARY_KEY)) {
                throw new DuplicateKey();
            }
            throw exception;
        }
    }
}
