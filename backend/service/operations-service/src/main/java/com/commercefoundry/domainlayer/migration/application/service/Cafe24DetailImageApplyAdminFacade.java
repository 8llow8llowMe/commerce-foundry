package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobConcurrentRegistrationProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyRegisteredResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageApplyPresenter;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageApplyRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageApplyAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageApplyRegistrationProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferJobProcessor;
import java.util.Optional;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 등록 경합 뒤 승자 재조회가 작업 엔진의 등록 트랜잭션 밖이어야 해서 이 Facade 에 트랜잭션을 걸지 않는다. */
@Slf4j
@Service
@RequiredArgsConstructor
public class Cafe24DetailImageApplyAdminFacade implements Cafe24DetailImageApplyAdminUseCase {

    private final Cafe24DetailImageApplyRegistrationProcessor registration;
    private final JobContextReadProcessor results;
    private final JobConcurrentRegistrationProcessor jobs;
    private final Cafe24DetailImageApplyPresenter presenter;

    @Override
    public Cafe24DetailImageApplyRegisteredResponse register(Cafe24DetailImageApplyRegisterCommand command) {
        Long jobId = null;
        try {
            registration.requireAcceptable(command);
            Optional<JobSucceededResult> transfer = guarded(
                () -> results.findSucceededResult(command.transferJobId(), Cafe24DetailImageTransferJobProcessor.TYPE));
            JobRequest prepared = registration.prepare(command, transfer);
            Job job = guarded(() -> jobs.registerOrJoinActive(prepared).job());
            registration.requireSameRequest(job, prepared);
            jobId = job.id();
            return presenter.registered(jobId);
        } finally {
            registration.registered(command, jobId);
        }
    }

    /** 작업 엔진 · DB 오류의 원문과 cause 는 전달하지 않고 예외 이름만 남긴다. */
    private static <T> T guarded(Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException failure) {
            log.warn("cafe24 detail image apply registration failed. causeType={}", failure.getClass().getSimpleName());
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_APPLY_UNAVAILABLE);
        }
    }
}
