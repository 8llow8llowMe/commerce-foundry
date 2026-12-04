package com.commercefoundry.domainlayer.job.application.service.processor;

import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reads the job domain in the transaction coordinated by the calling facade. */
@Component
@RequiredArgsConstructor
public class JobContextReadProcessor {
    private final JobRepositoryPort repository;

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Optional<Job> findById(long jobId) {
        return repository.findById(jobId);
    }

    /**
     * 선택적인 연관 결과만 읽는다. 빈 결과나 조회 실패는 호출자가 기존 응답과 별개로 처리한다.
     * 호출 Facade 의 트랜잭션을 따르는 {@link #findById} 와 달리 자기 읽기 경계를 연다 — 선택 조회 실패가 호출자 트랜잭션을 rollback-only 로 만들지 않게 하기 위해서다.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<JobSucceededResult> findSucceededResult(long jobId, String type) {
        return repository.findSucceededResultJson(jobId, type).map(json -> new JobSucceededResult(type, json));
    }

    /** 일반 조회와 분리해 선택적인 후속 작업만 읽는다. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<JobSucceededResult> findSucceededSystemResult(String type, String dedupKey) {
        return repository.findSucceededSystemResultJson(type, dedupKey).map(json -> new JobSucceededResult(type, json));
    }
}
