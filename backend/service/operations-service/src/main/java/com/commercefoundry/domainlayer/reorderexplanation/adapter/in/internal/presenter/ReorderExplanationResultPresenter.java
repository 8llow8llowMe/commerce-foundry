package com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.in.internal.dto.response.ReorderExplanationResultResponse.Item;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationResultCandidate;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ReorderExplanationResultPresenter {

    public ReorderExplanationResultResponse present(Instant calculatedAt, List<ReorderExplanationResultCandidate> candidates) {
        var items = candidates.stream()
            .map(candidate -> new Item(Long.toString(candidate.skuId()), candidate.explanation(), candidate.generatedAt().toString()))
            .toList();
        return new ReorderExplanationResultResponse(calculatedAt.toString(), items);
    }
}
