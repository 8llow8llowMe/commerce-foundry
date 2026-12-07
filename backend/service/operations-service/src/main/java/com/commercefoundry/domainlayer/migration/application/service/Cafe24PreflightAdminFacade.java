package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24PreflightRegisteredResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24PreflightPresenter;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24PreflightAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightRegistrationProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ProductPreflightJobProcessor;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 비공개 원본 확인과 등록 경합 후 승자 재조회는 작업 엔진의 등록 트랜잭션 밖에서 실행한다. */
@Service
@RequiredArgsConstructor
public class Cafe24PreflightAdminFacade implements Cafe24PreflightAdminUseCase {

    private final Cafe24PreflightRegistrationProcessor registration;
    private final JobRegistrationProcessor jobs;
    private final Cafe24PreflightPresenter presenter;

    @Override
    public Cafe24PreflightRegisteredResponse register(Cafe24PreflightRegisterCommand command) {
        Long jobId = null;
        try {
            var sources = registration.validateSources(command);
            String key = registration.deduplicationKey(command.memberId(), command.requestKey());
            var active = findActive(Cafe24ProductPreflightJobProcessor.TYPE, key);
            Job job;
            if (active.isPresent()) {
                job = active.get();
                registration.requireSameRequest(job, command, sources);
            } else {
                var prepared = registration.prepare(command, sources, key);
                job = registerJob(prepared);
                registration.requireSameSnapshot(job, prepared);
            }
            jobId = job.id();
            return presenter.registered(jobId);
        } finally {
            registration.registered(command.memberId(), jobId);
        }
    }

    private Job registerJob(JobRequest request) {
        try {
            return jobs.register(request).job();
        } catch (RuntimeException exception) {
            // 등록 트랜잭션이 끝난 뒤에만 같은 멱등 키로 먼저 저장한 작업을 볼 수 있다.
            return findActive(request.type(), request.dedupKey())
                .orElseThrow(() -> new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE));
        }
    }

    private Optional<Job> findActive(String type, String key) {
        try {
            return jobs.findActiveByDedupKey(type, key);
        } catch (RuntimeException exception) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
    }
}
