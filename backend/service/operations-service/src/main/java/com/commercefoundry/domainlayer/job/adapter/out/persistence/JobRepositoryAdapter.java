package com.commercefoundry.domainlayer.job.adapter.out.persistence;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobRepository;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.mapper.JobMapper;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.port.out.query.ExpiredJobLeaseQueryResult;
import com.commercefoundry.domainlayer.job.application.port.out.query.JobSummaryQueryResult;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.persistence.util.ConstraintViolations;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * 쓰기는 모두 바로 flush 한다 — 유니크 키 위반 · 버전 충돌을 이 자리에서 드러내 도메인 409 로 바꾼다.
 * 커밋 시점까지 미루면 트랜잭션 밖에서 터져 {@code JobException} 으로 바꿀 수 없다.
 */
@Component
@RequiredArgsConstructor
public class JobRepositoryAdapter implements JobRepositoryPort {

    static final String ACTIVE_DEDUP_KEY_CONSTRAINT = "uk_job_type_active_dedup_key";

    private final JobRepository jobRepository;
    private final JobMapper jobMapper;
    private final EntityManager entityManager;

    @Override
    public Optional<Job> findById(long jobId) {
        return jobRepository.findById(jobId).map(jobMapper::toDomain);
    }

    @Override
    public Optional<Job> findByIdForUpdate(long jobId) {
        return Optional.ofNullable(entityManager.find(
            JobEntity.class, jobId, LockModeType.PESSIMISTIC_WRITE, Map.of("jakarta.persistence.lock.timeout", 0)
        )).map(jobMapper::toDomain);
    }

    /** 권한으로 허용된 종류와 요청자 범위를 DB에서 함께 거른다. */
    @Override
    public Page<JobSummaryQueryResult> findSummaryPage(JobStatus status, Set<String> types, long adminMemberId, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size);
        if (types.isEmpty()) {
            return Page.empty(pageable);
        }
        Page<JobEntity> jobs = status == null
            ? jobRepository.findVisiblePage(types, JobRequesterAccess.REQUESTER_ONLY_TYPES, adminMemberId, pageable)
            : jobRepository.findVisiblePageByStatus(status, types, JobRequesterAccess.REQUESTER_ONLY_TYPES, adminMemberId, pageable);
        return jobs.map(JobRepositoryAdapter::toSummary);
    }

    @Override
    public Optional<JobSummaryQueryResult> findVisibleSummary(long jobId, long adminMemberId) {
        return jobRepository.findVisibleById(jobId, JobRequesterAccess.REQUESTER_ONLY_TYPES, adminMemberId)
            .map(JobRepositoryAdapter::toSummary);
    }

    @Override
    public Optional<String> findSucceededResultJson(long jobId, String type) {
        return jobRepository.findResultJson(jobId, type, JobStatus.SUCCEEDED);
    }

    @Override
    public Optional<String> findSucceededSystemResultJson(String type, String dedupKey) {
        return entityManager.createQuery("""
            select j.resultJson from JobEntity j
            where j.type = :type and j.dedupKey = :dedupKey and j.status = :status
                and j.requestedByMemberId is null and j.resultJson is not null
            order by j.id desc
            """, String.class)
            .setParameter("type", type)
            .setParameter("dedupKey", dedupKey)
            .setParameter("status", JobStatus.SUCCEEDED)
            .setMaxResults(1)
            .getResultList()
            .stream()
            .findFirst();
    }

    /** 요청 시각은 행의 생성 시각(감사 칸)이다 — 도메인 {@code Job} 에는 없다. */
    private static JobSummaryQueryResult toSummary(JobEntity entity) {
        return new JobSummaryQueryResult(
            entity.getId(), entity.getType(), entity.getStatus(), entity.getProgressPercent(), entity.getProgressMessage(),
            entity.isCancelRequested(), entity.getErrorCode(), entity.getCreatedAt(), entity.getFinishedAt()
        );
    }

    @Override
    public Optional<Job> findActiveByDedupKey(String type, String dedupKey) {
        return jobRepository.findByTypeAndActiveDedupKey(type, dedupKey).map(jobMapper::toDomain);
    }

    @Override
    public boolean existsByDedupKey(String type, String dedupKey) {
        return jobRepository.existsByTypeAndDedupKey(type, dedupKey);
    }

    @Override
    public List<ExpiredJobLeaseQueryResult> findExpiredLeases(Instant now, ExpiredJobLeaseQueryResult after, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        if (after == null) {
            return jobRepository.findExpiredLeases(JobStatus.RUNNING, now, Limit.of(limit));
        }
        return jobRepository.findExpiredLeasesAfter(JobStatus.RUNNING, now, after.leaseExpiresAt(), after.jobId(), Limit.of(limit));
    }

    /**
     * 새 작업(버전 null → persist)을 INSERT 한다. 멱등 키 유니크 키 위반만 {@code JOB_DEDUP_CONFLICT} 로 바꾼다 — 제약 이름으로 가린다.
     * 그 밖의 위반(Snowflake 아이디 충돌 등)은 예상 밖이라 그대로 올린다.
     */
    @Override
    public Job insert(Job job) {
        if (job.version() != null) {
            throw new IllegalArgumentException("이미 저장한 작업은 INSERT 할 수 없습니다. jobId=" + job.id());
        }
        try {
            return jobMapper.toDomain(jobRepository.saveAndFlush(jobMapper.toEntity(job)));
        } catch (DataIntegrityViolationException exception) {
            if (ConstraintViolations.violates(exception, ACTIVE_DEDUP_KEY_CONSTRAINT)) {
                throw new JobException(JobErrorCode.JOB_DEDUP_CONFLICT, exception);
            }
            throw exception;
        }
    }

    /**
     * 버전이 있는 작업을 merge 한다. 읽은 뒤 다른 트랜잭션이 커밋했으면(전이 · heartbeat · 취소 요청 모두 버전을 올린다) merge(버전 비교) 또는 flush 의
     * {@code UPDATE ... where version = ?} 가 0행이 되어 {@link ObjectOptimisticLockingFailureException} 이 난다.
     */
    @Override
    public Job update(Job job) {
        if (job.version() == null) {
            throw new IllegalArgumentException("저장하지 않은 작업은 갱신할 수 없습니다. jobId=" + job.id());
        }
        try {
            return jobMapper.toDomain(jobRepository.saveAndFlush(jobMapper.toEntity(job)));
        } catch (ObjectOptimisticLockingFailureException exception) {
            throw new JobException(JobErrorCode.JOB_CONFLICT, exception);
        }
    }

    @Override
    public int heartbeat(long jobId, String workerId, int attempt, Integer progressPercent, String progressMessage, Instant leaseExpiresAt, Instant now) {
        return jobRepository.heartbeat(jobId, JobStatus.RUNNING, workerId, attempt, progressPercent, progressMessage, leaseExpiresAt, now);
    }

    @Override
    public int requestCancel(long jobId, Long memberId, Instant now) {
        return jobRepository.requestCancel(jobId, JobStatus.RUNNING, memberId, now);
    }
}
