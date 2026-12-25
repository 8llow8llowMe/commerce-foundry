package com.commercefoundry.domainlayer.job.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.entity.JobEntity;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

public interface JobSystemObservationRepository extends Repository<JobEntity, Long> {

    /** 성공 결과와 요청한 유형의 실패 근거만 읽는다. 입력 JSON은 조회하지 않는다. */
    @Query("""
        select new com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation(j.id, j.status, j.errorCode, j.errorMessage, j.resultJson)
        from JobEntity j
        where j.type = :type and j.requestedByMemberId is null
          and ((j.status = :succeeded and j.resultJson is not null) or (j.status in :failureStates and j.errorCode = :failureCode))
        order by j.id desc
        """)
    List<JobSystemObservation> findRecentOutcomes(String type, JobStatus succeeded, Set<JobStatus> failureStates, String failureCode, Limit limit);

    /** 기준 시각 전에 끝난 성공 결과만 읽는다. 상한은 기준 시각을 적용한 뒤에 센다. */
    @Query("""
        select new com.commercefoundry.domainlayer.job.domain.model.JobSystemCompletion(j.id, j.startedAt, j.finishedAt, j.resultJson)
        from JobEntity j
        where j.type = :type and j.requestedByMemberId is null
          and j.status = :succeeded and j.resultJson is not null and j.finishedAt < :finishedBefore
        order by j.id desc
        """)
    List<JobSystemCompletion> findRecentCompletions(String type, JobStatus succeeded, Instant finishedBefore, Limit limit);

    @Query("""
        select j.id as jobId, j.status as status
        from JobEntity j
        where j.type = :type and j.dedupKey = :dedupKey and j.requestedByMemberId is null
        order by j.id desc
        """)
    List<SystemJobProjection> findLatestByDedupKey(String type, String dedupKey, Limit limit);

    @Query("""
        select j.dedupKey as dedupKey, j.status as status, case when j.errorCode is not null then true else false end as hasError
        from JobEntity j
        where j.type = :type and j.dedupKey in :dedupKeys and j.requestedByMemberId is null
          and not exists (
            select otherJob.id from JobEntity otherJob
            where otherJob.type = j.type and otherJob.dedupKey = j.dedupKey and otherJob.requestedByMemberId is null
              and otherJob.id <> j.id
          )
        """)
    List<ExecutionStatusProjection> findUniqueExecutionStatuses(String type, Set<String> dedupKeys);

    interface ExecutionStatusProjection {

        String getDedupKey();

        JobStatus getStatus();

        boolean getHasError();
    }

    interface SystemJobProjection {

        long getJobId();

        JobStatus getStatus();
    }
}
