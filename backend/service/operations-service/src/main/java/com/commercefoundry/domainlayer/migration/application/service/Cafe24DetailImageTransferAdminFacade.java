package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferRegisteredResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageTransferPresenter;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageTransferAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferRegistrationProcessor;
import java.util.Arrays;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 등록 경합 뒤 승자 재조회가 작업 엔진의 등록 트랜잭션 밖이어야 해서 이 Facade 에 트랜잭션을 걸지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class Cafe24DetailImageTransferAdminFacade implements Cafe24DetailImageTransferAdminUseCase {

    private final Cafe24DetailImageTransferRegistrationProcessor registration;
    private final JobRegistrationProcessor jobs;
    private final Cafe24DetailImageTransferPresenter presenter;

    @Override
    public Cafe24DetailImageTransferRegisteredResponse register(Cafe24DetailImageTransferRegisterCommand command) {
        Long jobId = null;
        try {
            JobRequest prepared = registration.prepare(command);
            Job job = registerJob(prepared);
            registration.requireSameRequest(job, prepared);
            jobId = job.id();
            return presenter.registered(jobId);
        } finally {
            registration.registered(command.memberId(), jobId);
        }
    }

    /** 같은 상품의 활성 작업이 있으면 엔진이 그 작업을 돌려준다. */
    private Job registerJob(JobRequest request) {
        try {
            return jobs.register(request).job();
        } catch (RuntimeException exception) {
            return findActive(request, exception).orElseThrow(() -> unavailable(exception));
        }
    }

    private Optional<Job> findActive(JobRequest request, RuntimeException registerFailure) {
        try {
            return jobs.findActiveByDedupKey(request.type(), request.dedupKey());
        } catch (RuntimeException exception) {
            throw unavailable(registerFailure, exception);
        }
    }

    /** 원문과 cause 는 전달하지 않고 예외 이름만 남긴다. */
    private static MigrationException unavailable(RuntimeException... failures) {
        log.warn("cafe24 detail image transfer registration failed. causeTypes={}",
            Arrays.stream(failures).map(failure -> failure.getClass().getSimpleName()).toList());
        return new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE);
    }
}
