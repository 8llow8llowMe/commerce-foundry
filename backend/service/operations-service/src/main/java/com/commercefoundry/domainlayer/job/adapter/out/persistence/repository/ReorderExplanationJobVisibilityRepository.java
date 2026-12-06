package com.commercefoundry.domainlayer.job.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface ReorderExplanationJobVisibilityRepository extends Repository<JobEntity, Long> {

    @Query("""
        select j.id from JobEntity j
        where j.id in :jobIds and j.requestedByMemberId = :requestedByMemberId
          and j.type = :type and j.status = :status and j.cancelRequested = false and j.resultJson is not null
        """)
    List<Long> findVisibleIds(List<Long> jobIds, long requestedByMemberId, String type, JobStatus status);
}
