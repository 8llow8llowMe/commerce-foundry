package com.commercefoundry.domainlayer.job.application.service.processor;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.domain.model.JobRegistration;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 같은 멱등 키 동시 등록에서 진 쪽이 이긴 활성 작업을 받는 등록 — {@code JobRegisterFacade} 와 같은 규칙을 다른 컨텍스트의 Facade 가 쓰도록 Processor 로 둔다
 * (다른 컨텍스트는 이 컨텍스트의 예외를 해석하지 않는다, {@code architecture-guide.md} §3 컨텍스트 간 의존 규칙).
 *
 * <p>트랜잭션을 걸지 않는다 — INSERT 가 유니크 키에서 지면 PostgreSQL 이 그 트랜잭션을 중단시켜 이긴 작업을 같은 트랜잭션에서 다시 읽을 수 없다.
 * 등록({@link JobRegistrationProcessor#register})과 다시 읽기({@link JobRegistrationProcessor#findActiveByDedupKey})가 각자 트랜잭션을 연다.
 * 호출하는 쪽도 트랜잭션 밖에서 불러야 한다.
 */
@Component
@RequiredArgsConstructor
public class JobConcurrentRegistrationProcessor {

    private final JobRegistrationProcessor jobRegistrationProcessor;

    /**
     * @return 새로 만든 작업, 같은 키의 기존 활성 작업, 또는 동시 등록에서 이긴 활성 작업({@link JobRegistration#created()} false)
     * @throws JobException {@link JobRegistrationProcessor#register} 와 같다. 단 {@code JOB_DEDUP_CONFLICT} 는 이긴 작업이 그 사이 끝나 활성 키가 비었을 때만 던진다
     */
    public JobRegistration registerOrJoinActive(JobRequest request) {
        try {
            return jobRegistrationProcessor.register(request);
        } catch (JobException exception) {
            if (exception.getErrorCode() != JobErrorCode.JOB_DEDUP_CONFLICT || request.dedupKey() == null) {
                throw exception;
            }
            // 이긴 쪽이 커밋한 뒤라 새 트랜잭션에서 보인다. 그 사이 이미 끝났으면 충돌을 그대로 알린다 — 다시 시도하면 새로 등록된다
            return jobRegistrationProcessor.findActiveByDedupKey(request.type(), request.dedupKey())
                .map(winner -> new JobRegistration(winner, false))
                .orElseThrow(() -> exception);
        }
    }
}
