package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;

public interface ReorderExplanationRegistrationSnapshotPort {

    Facts load(Key key);
}
