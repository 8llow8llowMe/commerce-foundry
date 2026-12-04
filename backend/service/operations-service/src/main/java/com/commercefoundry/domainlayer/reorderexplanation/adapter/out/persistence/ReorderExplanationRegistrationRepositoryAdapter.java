package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationInputEntity.StorageKey;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.persistence.entity.ReorderExplanationRegistrationEntity;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationRegistration;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ReorderExplanationRegistrationRepositoryAdapter implements ReorderExplanationRegistrationPort {

    private final EntityManager entityManager;

    @Override
    public Optional<ReorderExplanationRegistration> find(Key key) {
        return Optional.ofNullable(entityManager.find(ReorderExplanationRegistrationEntity.class, new StorageKey(key)))
            .map(ReorderExplanationRegistrationEntity::toDomain);
    }

    @Override
    public void insert(ReorderExplanationRegistration registration) {
        entityManager.persist(new ReorderExplanationRegistrationEntity(registration));
        entityManager.flush();
    }
}
