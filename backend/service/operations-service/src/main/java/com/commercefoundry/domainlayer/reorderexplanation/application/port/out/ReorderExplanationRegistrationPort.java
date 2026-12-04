package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationRegistration;
import java.util.Optional;

public interface ReorderExplanationRegistrationPort {

    Optional<ReorderExplanationRegistration> find(Key key);

    void insert(ReorderExplanationRegistration registration);
}
