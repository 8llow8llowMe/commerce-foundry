package com.commercefoundry.domainlayer.reorderexplanation.application.port.in;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationRegistrationResponse;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationRegistrationCommand;

public interface ReorderExplanationRegistrationUseCase {

    ReorderExplanationRegistrationResponse register(ReorderExplanationRegistrationCommand command);
}
