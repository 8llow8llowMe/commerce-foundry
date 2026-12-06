package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationResultCandidate;
import java.util.List;

public interface ReorderExplanationResultPort {

    List<ReorderExplanationResultCandidate> findCandidates(ReorderExplanationResultQuery query);
}
