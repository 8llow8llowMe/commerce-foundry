package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.domainlayer.reorderexplanation.application.command.ReorderExplanationResultQuery;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationResultPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationResultCandidate;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ReorderExplanationResultProcessor {

    private final ReorderExplanationResultPort results;

    public List<ReorderExplanationResultCandidate> findCandidates(ReorderExplanationResultQuery query) {
        var bySku = results.findCandidates(query).stream()
            .collect(Collectors.toMap(ReorderExplanationResultCandidate::skuId, Function.identity()));
        return query.skuIds().stream().map(bySku::get).filter(Objects::nonNull).toList();
    }
}
