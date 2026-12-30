package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageApplyJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.dto.response.Cafe24DetailImageTransferJobResponse;
import com.commercefoundry.domainlayer.migration.adapter.in.admin.presenter.Cafe24DetailImageJobPresenter;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.in.Cafe24DetailImageJobAdminUseCase;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageApplyJobProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageJobSummaryProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferJobProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 상세 이미지 작업의 이관 값만 읽는다. 상태 · 진행 · 실패 안내는 공통 작업 상세가 보여 준다. 기능이 꺼져 있어도 읽는다. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class Cafe24DetailImageJobAdminFacade implements Cafe24DetailImageJobAdminUseCase {

    private final JobContextReadProcessor jobs;
    private final Cafe24DetailImageJobSummaryProcessor summaries;
    private final Cafe24DetailImageJobPresenter presenter;

    @Override
    public Cafe24DetailImageTransferJobResponse getTransferJob(long transferJobId, long adminMemberId) {
        return presenter.toResponse(summaries.summarizeTransfer(find(transferJobId, Cafe24DetailImageTransferJobProcessor.TYPE, adminMemberId)));
    }

    @Override
    public Cafe24DetailImageApplyJobResponse getApplyJob(long applyJobId, long adminMemberId) {
        return presenter.toResponse(summaries.summarizeApply(find(applyJobId, Cafe24DetailImageApplyJobProcessor.TYPE, adminMemberId)));
    }

    /** 종류와 가시성을 입력 · 결과를 읽기 전에 거른다. 이유를 나누지 않는다. */
    private Job find(long jobId, String type, long adminMemberId) {
        return jobs.findById(jobId)
            .filter(job -> type.equals(job.type()) && JobRequesterAccess.isVisibleTo(job.type(), job.requestedByMemberId(), adminMemberId))
            .orElseThrow(() -> new MigrationException(MigrationErrorCode.DETAIL_IMAGE_JOB_NOT_FOUND));
    }
}
