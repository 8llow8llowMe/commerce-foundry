package com.commercefoundry.domainlayer.job.application.service.processor;

import com.commercefoundry.domainlayer.job.application.port.out.ReorderExplanationJobVisibilityPort;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ReorderExplanationJobVisibilityProcessor {

    private final ReorderExplanationJobVisibilityPort visibility;

    public Set<Long> findVisibleJobIds(List<Long> jobIds, long requestedByMemberId) {
        return visibility.findVisibleJobIds(jobIds, requestedByMemberId);
    }
}
