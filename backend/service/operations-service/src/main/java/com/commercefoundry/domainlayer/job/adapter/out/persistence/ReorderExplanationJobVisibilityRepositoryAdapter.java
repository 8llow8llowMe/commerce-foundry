package com.commercefoundry.domainlayer.job.adapter.out.persistence;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.ReorderExplanationJobVisibilityRepository;
import com.commercefoundry.domainlayer.job.application.port.out.ReorderExplanationJobVisibilityPort;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class ReorderExplanationJobVisibilityRepositoryAdapter implements ReorderExplanationJobVisibilityPort {

    private final ReorderExplanationJobVisibilityRepository repository;

    @Override
    public Set<Long> findVisibleJobIds(List<Long> jobIds, long requestedByMemberId) {
        return Set.copyOf(repository.findVisibleIds(jobIds, requestedByMemberId, JobRequesterAccess.REORDER_EXPLANATION, JobStatus.SUCCEEDED));
    }
}
