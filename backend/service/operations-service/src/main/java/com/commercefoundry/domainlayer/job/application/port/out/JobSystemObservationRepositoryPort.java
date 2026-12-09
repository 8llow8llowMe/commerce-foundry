package com.commercefoundry.domainlayer.job.application.port.out;

import com.commercefoundry.domainlayer.job.domain.model.JobSystemExecutionStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface JobSystemObservationRepositoryPort {

    List<JobSystemObservation> findRecentOutcomes(String type, String failureCode);

    Optional<JobSystemObservation> findLatestByDedupKey(String type, String dedupKey);

    Map<String, JobSystemExecutionStatus> findUniqueExecutionStatuses(String type, Set<String> dedupKeys);
}
