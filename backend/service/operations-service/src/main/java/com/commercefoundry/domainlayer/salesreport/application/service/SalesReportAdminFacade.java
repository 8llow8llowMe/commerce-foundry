package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRegistrationProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.item.SalesReportAdminItem;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportAdminResponse;
import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.presenter.SalesReportAdminPresenter;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportStoredSummary;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportAdminUseCase;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportAdminProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportJobProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportSummaryProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.persistence.dto.PageResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 어드민 매출 리포트 (#220 PR3b). 트랜잭션을 Facade 에 걸지 않는다 — 작업 등록({@link JobRegistrationProcessor#register})이 자기 트랜잭션을 열고,
 * 같은 요청 키가 동시에 들어와 진 쪽은 그 트랜잭션이 롤백된 뒤 새 읽기 트랜잭션에서 이긴 작업을 읽어야 해서다(관례: {@code JobRegisterFacade}).
 * 목록 · 상세는 저장소 Processor 의 읽기 트랜잭션이다. 작업 엔진은 그 컨텍스트의 Processor 로만 부르고 돌려받은 domain(Job)만 자기 Processor 에 넘긴다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SalesReportAdminFacade implements SalesReportAdminUseCase {

    private final SalesReportAdminProcessor admin;
    private final SalesReportStoreProcessor store;
    private final JobRegistrationProcessor jobRegistration;
    private final JobContextReadProcessor jobs;
    private final SalesReportSummaryProcessor summaries;
    private final SalesReportAdminPresenter presenter;

    @Override
    public SalesReportAdminResponse.Accepted register(long memberId, String requestKey, SalesReportPeriodUnit periodUnit, LocalDate date) {
        Long jobId = null;
        try {
            SalesReportPeriod period = admin.resolvePeriod(periodUnit.toDomain(), date);
            JobRequest request = admin.jobRequest(memberId, requestKey, period);
            Job job = registerJob(request);
            admin.requireSameRequest(job, request);
            jobId = job.id();
            return presenter.accepted(job.id(), period);
        } finally {
            admin.registered(memberId, jobId, jobId != null);
        }
    }

    private Job registerJob(JobRequest request) {
        try {
            return jobRegistration.register(request).job();
        } catch (RuntimeException exception) {
            // 작업 엔진 예외 타입은 ExceptionHandler 에서만 번역한다(H8). 같은 키 동시 등록에서 졌으면 이긴 작업이 새 트랜잭션에서 보인다 —
            // 그 작업을 돌려주고, 없으면(그 사이 끝났거나 다른 실패) 원래 예외를 그대로 던진다
            return jobRegistration.findActiveByDedupKey(request.type(), request.dedupKey()).orElseThrow(() -> exception);
        }
    }

    @Override
    public PageResponse<SalesReportAdminItem> getReports(SalesReportPeriodUnit periodUnit, int page, int size) {
        return presenter.toPageResponse(store.findPage(periodUnit == null ? null : periodUnit.toDomain(), page, size));
    }

    @Override
    public SalesReportAdminResponse getReport(long reportId) {
        SalesReportInfo report = store.get(reportId);
        return presenter.toResponse(report, findSummary(report));
    }

    private List<String> findSummary(SalesReportInfo report) {
        Long jobId = report.jobId();
        if (jobId == null) {
            return List.of();
        }
        try {
            Optional<SalesReportStoredSummary> stored = jobs.findSucceededSystemResult(SalesReportSummaryProcessor.TYPE, SalesReportSummaryProcessor.dedupKey(jobId))
                .flatMap(result -> summaries.readResult(jobId, report.reportId(), result.resultJson()))
                .filter(summary -> summaries.matchesSnapshot(summary, report));
            if (stored.isEmpty()) {
                return List.of();
            }
            return jobs.findSucceededResult(jobId, SalesReportJobProcessor.TYPE)
                .map(JobSucceededResult::resultJson)
                .flatMap(store::parseJobResultReportId)
                .filter(parentReportId -> parentReportId == report.reportId())
                .map(parentReportId -> stored.get().lines())
                .orElseGet(List::of);
        } catch (RuntimeException ignored) {
            log.warn("sales report ai summary lookup failed. reportId={}", report.reportId());
            return List.of();
        }
    }
}
