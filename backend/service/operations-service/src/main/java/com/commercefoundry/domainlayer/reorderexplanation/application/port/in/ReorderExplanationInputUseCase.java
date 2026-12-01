package com.commercefoundry.domainlayer.reorderexplanation.application.port.in;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;

public interface ReorderExplanationInputUseCase {

    ReorderExplanationInput prepare(PrepareReorderExplanationInputCommand command);
}
