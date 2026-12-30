package com.commercefoundry.domainlayer.operationsassistant.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobCancelledException;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingQueryProcessor;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenSnapshot;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportStoreProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영 비서 작업 처리기의 읽기 경계 — 실행 중인 작업 행의 요청자, 매출 집계, 탐지 결과 건수를 읽기만 한다. 읽기마다 짧은 트랜잭션을 열고 닫으므로
 * 그 사이의 권한 조회 · 모델 호출 동안 커넥션을 잡지 않는다.
 */
@Service
@RequiredArgsConstructor
public class AssistantJobSourceFacade {

    static final String EXECUTION_INVALID = "ASSISTANT_SALES_EXECUTION_INVALID";

    private final Clock clock;
    private final JobContextReadProcessor jobs;
    private final SalesReportStoreProcessor reports;
    private final AssistantFindingQueryProcessor findings;

    /**
     * 이 실행이 아직 저장된 작업 행을 쥐고 있는지 확인하고 요청자를 돌려준다.
     *
     * @throws JobExecutionException 종류 · 시도 · 입력이 저장 행과 다르거나 요청자가 없다 (재시도 안 함)
     * @throws JobCancelledException lease 를 잃었거나 취소를 요청받았다
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public long runningRequester(JobExecution execution, String expectedType) {
        if (!expectedType.equals(execution.type()) || execution.jobId() <= 0) {
            throw new JobExecutionException(EXECUTION_INVALID, false);
        }
        var job = jobs.findById(execution.jobId())
            .filter(row -> row.id() == execution.jobId() && expectedType.equals(row.type()) && row.status() == JobStatus.RUNNING
                && row.attempt() == execution.attempt() && row.payloadJson().equals(execution.payloadJson())
                && row.requestedByMemberId() != null && row.requestedByMemberId() > 0)
            .orElseThrow(() -> new JobExecutionException(EXECUTION_INVALID, false));
        if (!job.isOwnedBy(execution.workerId(), execution.attempt()) || !job.leaseExpiresAt().isAfter(clock.instant())) {
            throw new JobCancelledException(JobCancelledException.Reason.LEASE_LOST);
        }
        if (job.cancelRequested()) {
            throw new JobCancelledException(JobCancelledException.Reason.CANCEL_REQUESTED);
        }
        return job.requestedByMemberId();
    }

    /** 트랜잭션은 매출 컨텍스트가 {@code REQUIRES_NEW} 로 연다 — 여기서 또 열면 바깥 트랜잭션이 커넥션을 하나 더 잡는다. */
    public SalesRangeTotals readSalesTotals(LocalDate startDate, LocalDate endDate, ZoneId zone) {
        return reports.readRangeTotals(startDate, endDate, zone);
    }

    /**
     * 그 종류에서 지금 확인이 필요한(OPEN) 탐지 결과의 심각도별 건수와 마지막 스캔의 상태. 안쪽에 트랜잭션이 없어 여기서 연다.
     * 두 질의 사이에 스캔이 저장돼도 건수와 상태가 서로 다른 스캔의 값으로 섞이지 않게 한 시점({@code REPEATABLE_READ})으로 읽는다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public AssistantFindingOpenSnapshot readOpenFindings(AssistantFindingType type) {
        return findings.openSnapshot(type);
    }
}
