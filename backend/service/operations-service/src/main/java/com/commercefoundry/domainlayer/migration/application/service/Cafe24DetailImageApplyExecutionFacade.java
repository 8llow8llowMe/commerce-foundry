package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 반영 작업이 되돌릴 수 없는 일을 하기 직전에 저장된 작업 상태를 읽는 경계다. */
@Service
@RequiredArgsConstructor
public class Cafe24DetailImageApplyExecutionFacade {

    private final JobContextReadProcessor jobs;
    private final Clock clock;

    /**
     * {@code checkpoint} 는 취소를 heartbeat 주기만큼 늦게 알려 주므로 작업 행을 직접 확인한다.
     *
     * @throws JobCancelledException 취소 요청을 받았거나 이 시도가 더는 작업을 소유하지 않는다
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public void requireStillWanted(JobExecution execution) {
        var job = jobs.findById(execution.jobId())
            .filter(current -> current.isOwnedBy(execution.workerId(), execution.attempt()) && current.leaseExpiresAt().isAfter(clock.instant()))
            .orElseThrow(() -> new JobCancelledException(JobCancelledException.Reason.LEASE_LOST));
        if (job.cancelRequested()) {
            throw new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED);
        }
    }
}
