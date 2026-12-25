package com.commercefoundry.domainlayer.job.adapter.out.persistence;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobSystemObservationRepository;
import com.commercefoundry.domainlayer.job.application.port.out.JobSystemObservationRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemExecutionStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class JobSystemObservationRepositoryAdapter implements JobSystemObservationRepositoryPort {

    private static final Limit LATEST_ONLY = Limit.of(1);
    private static final Limit RECENT_OUTCOME_LIMIT = Limit.of(128);
    private static final Set<JobStatus> FAILURE_STATES = Set.of(JobStatus.QUEUED, JobStatus.RUNNING, JobStatus.FAILED);

    private final JobSystemObservationRepository repository;

    @Override
    public List<JobSystemObservation> findRecentOutcomes(String type, String failureCode) {
        return repository.findRecentOutcomes(type, JobStatus.SUCCEEDED, FAILURE_STATES, failureCode, RECENT_OUTCOME_LIMIT);
    }

    @Override
    public List<JobSystemCompletion> findRecentCompletions(String type, Instant finishedBefore) {
        return repository.findRecentCompletions(type, JobStatus.SUCCEEDED, finishedBefore, RECENT_OUTCOME_LIMIT);
    }

    @Override
    public Optional<JobSystemObservation> findLatestByDedupKey(String type, String dedupKey) {
        return repository.findLatestByDedupKey(type, dedupKey, LATEST_ONLY).stream()
            .findFirst()
            .map(row -> new JobSystemObservation(row.getJobId(), row.getStatus(), null, null, null));
    }

    @Override
    public Map<String, JobSystemExecutionStatus> findUniqueExecutionStatuses(String type, Set<String> dedupKeys) {
        return repository.findUniqueExecutionStatuses(type, dedupKeys).stream()
            .collect(Collectors.toMap(
                JobSystemObservationRepository.ExecutionStatusProjection::getDedupKey,
                row -> JobSystemExecutionStatus.from(row.getStatus(), row.getHasError())));
    }
}
