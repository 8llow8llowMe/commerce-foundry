package com.commercefoundry.domainlayer.contributionmargin.application.service;

import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportAcceptedResponse;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.dto.response.ContributionMarginReportDetailResponse;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.presenter.ContributionMarginReportAdminPresenter;
import com.commercefoundry.domainlayer.contributionmargin.adapter.in.admin.presenter.ContributionMarginReportDetailPresenter;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportErrorCode;
import com.commercefoundry.domainlayer.contributionmargin.application.exception.ContributionMarginReportException;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginReportJob;
import com.commercefoundry.domainlayer.contributionmargin.application.port.in.ContributionMarginReportAdminUseCase;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportExecutionGate;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportReadProcessor;
import com.commercefoundry.domainlayer.contributionmargin.application.service.processor.ContributionMarginReportRequestProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ContributionMarginReportAdminFacade implements ContributionMarginReportAdminUseCase {

    private final ContributionMarginReportRequestProcessor requests;
    private final ContributionMarginReportExecutionGate executionGate;
    private final JobRegistrationProcessor registration;
    private final JobHandlerProcessor handlers;
    private final ContributionMarginReportAdminPresenter presenter;
    private final JobContextReadProcessor jobReads;
    private final ContributionMarginReportReadProcessor reportReads;
    private final ContributionMarginReportDetailPresenter details;

    @Override
    @Transactional(readOnly = true)
    public ContributionMarginReportDetailResponse get(long reportId) {
        Job job = jobReads.findById(reportId)
            .filter(candidate -> ContributionMarginReportJob.TYPE.equals(candidate.type()) && candidate.status() == JobStatus.SUCCEEDED)
            .orElseThrow(() -> new ContributionMarginReportException(ContributionMarginReportErrorCode.REPORT_NOT_FOUND));
        return details.toResponse(reportReads.read(job.id(), job.finishedAt(), job.payloadJson(), job.resultJson()));
    }

    @Override
    public ContributionMarginReportAcceptedResponse register(long memberId, String requestKey, Instant from, Instant to, CurrencyCode currency) {
        Long acceptedJobId = null;
        try {
            JobRequest request = requests.jobRequest(memberId, requestKey, from, to, currency);
            // 설정이 꺼져 있으면 접수하지 않으며, 다른 권한으로 등록된 핸들러도 사용하지 않는다.
            if (!executionGate.enabled() || !handlers.readableTypes(Set.of(AdminPermission.COST_READ)).contains(request.type())) {
                throw new ContributionMarginReportException(ContributionMarginReportErrorCode.EXECUTION_UNAVAILABLE);
            }
            Job job = registerJob(request);
            requests.requireSameRequest(job, request);
            acceptedJobId = job.id();
            return presenter.accepted(acceptedJobId, from, to, currency);
        } finally {
            requests.audit(memberId, acceptedJobId);
        }
    }

    private Job registerJob(JobRequest request) {
        try {
            return registration.register(request).job();
        } catch (RuntimeException failure) {
            // 등록 트랜잭션이 롤백된 뒤 읽어 같은 키를 먼저 커밋한 활성 작업을 찾는다.
            return registration.findActiveByDedupKey(request.type(), request.dedupKey()).orElseThrow(() -> failure);
        }
    }
}
