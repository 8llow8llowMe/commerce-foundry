package com.commercefoundry.domainlayer.job.application.port.out;

import java.util.List;
import java.util.Set;

public interface ReorderExplanationJobVisibilityPort {

    Set<Long> findVisibleJobIds(List<Long> jobIds, long requestedByMemberId);
}
