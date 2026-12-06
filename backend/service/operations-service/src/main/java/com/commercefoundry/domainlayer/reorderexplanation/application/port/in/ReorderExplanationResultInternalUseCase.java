package com.commercefoundry.domainlayer.reorderexplanation.application.port.in;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;

public interface ReorderExplanationResultInternalUseCase {

    ReorderExplanationResultResponse find(ReorderExplanationResultQuery query);
}
