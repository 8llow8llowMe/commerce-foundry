package com.commercefoundry.domainlayer.job.application.service.processor;

import com.commercefoundry.domainlayer.job.application.port.out.JobSystemObservationRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemExecutionStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 호출 Facade가 연 트랜잭션에서 시스템 작업의 저장 근거에 한해 읽는다. */
@Component
@RequiredArgsConstructor
@Transactional(readOnly = true, propagation = Propagation.MANDATORY)
public class JobSystemObservationReadProcessor {

    private final JobSystemObservationRepositoryPort repository;

    /** 결과가 저장된 성공과 지정한 실패 코드가 남은 최근 작업을 ID 내림차순으로 읽는다. */
    public List<JobSystemObservation> findRecentOutcomes(String type, String failureCode) {
        return repository.findRecentOutcomes(type, failureCode);
    }

    /** 기준 시각보다 먼저 끝나고 결과가 저장된 최근 성공을 ID 내림차순으로 읽는다. */
    public List<JobSystemCompletion> findRecentCompletions(String type, Instant finishedBefore) {
        return repository.findRecentCompletions(type, finishedBefore);
    }

    public Optional<JobSystemObservation> findLatestByDedupKey(String type, String dedupKey) {
        return repository.findLatestByDedupKey(type, dedupKey);
    }

    /** 같은 종류와 키의 시스템 작업이 한 건인 경우에만 실행 상태를 읽는다. */
    public Map<String, JobSystemExecutionStatus> findUniqueExecutionStatuses(String type, Set<String> dedupKeys) {
        return repository.findUniqueExecutionStatuses(type, dedupKeys);
    }
}
