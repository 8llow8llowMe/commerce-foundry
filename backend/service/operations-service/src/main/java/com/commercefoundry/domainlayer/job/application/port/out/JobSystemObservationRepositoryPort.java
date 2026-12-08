package com.commercefoundry.domainlayer.job.application.port.out;

import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import java.util.List;
import java.util.Optional;

public interface JobSystemObservationRepositoryPort {

    List<JobSystemObservation> findRecentOutcomes(String type, String failureCode);

    Optional<JobSystemObservation> findLatestByDedupKey(String type, String dedupKey);
}
