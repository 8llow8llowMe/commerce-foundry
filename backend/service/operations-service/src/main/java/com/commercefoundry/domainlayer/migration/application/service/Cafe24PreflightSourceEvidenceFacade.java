package com.commercefoundry.domainlayer.migration.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.Evidence;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.Snapshot;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 인증된 요청자의 현재 권한으로 합성 사전 검증 원본을 확인하는 내부 경계다. 승인 판단은 별도다. */
@Service
public class Cafe24PreflightSourceEvidenceFacade {

    private final JobContextReadProcessor jobs;
    private final JobResultFileProcessor files;
    private final Cafe24PreflightSourceEvidenceProcessor evidence;
    private final TransactionTemplate read;

    public Cafe24PreflightSourceEvidenceFacade(JobContextReadProcessor jobs, JobResultFileProcessor files,
                                                Cafe24PreflightSourceEvidenceProcessor evidence, PlatformTransactionManager transactions) {
        this.jobs = jobs;
        this.files = files;
        this.evidence = evidence;
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setTimeout(2);
    }

    public Evidence read(long jobId, long requesterId, Set<AdminPermission> permissions) {
        requireAccess(jobId, requesterId, permissions);
        return readAndCheck(jobId, requesterId, null);
    }

    /** 후속 호출자는 쓰기 트랜잭션을 열기 직전에 현재 인증 권한으로 다시 검사한다. */
    public void recheck(long jobId, long requesterId, Set<AdminPermission> permissions, Evidence previous) {
        requireAccess(jobId, requesterId, permissions);
        evidence.requireScope(previous, jobId, requesterId);
        readAndCheck(jobId, requesterId, previous);
    }

    private Evidence readAndCheck(long jobId, long requesterId, Evidence previous) {
        var before = snapshot(jobId, requesterId);
        var current = evidence.read(before, previous);
        evidence.requireUnchanged(before, snapshot(jobId, requesterId));
        return current;
    }

    private Snapshot snapshot(long jobId, long requesterId) {
        // 작업과 결과가 같은 DB 스냅숏을 보게 하고, 원격 원본 GET 전에 트랜잭션을 닫는다.
        return read.execute(status -> {
            var job = jobs.findById(jobId)
                .filter(found -> found.id() == jobId && JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT.equals(found.type())
                    && JobRequesterAccess.isVisibleTo(found.type(), found.requestedByMemberId(), requesterId))
                .orElseThrow(() -> new MigrationException(MigrationErrorCode.PREFLIGHT_NOT_FOUND));
            return evidence.snapshot(job, files.downloadable(jobId));
        });
    }

    private static void requireAccess(long jobId, long requesterId, Set<AdminPermission> permissions) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("카페24 원본 확인은 쓰기 또는 읽기 트랜잭션 밖에서 실행해야 합니다.");
        }
        if (jobId < 1 || requesterId < 1 || permissions == null
            || !permissions.contains(AdminPermission.CATALOG_READ) || !permissions.contains(AdminPermission.REPORT_READ)) {
            throw new MigrationException(MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        }
    }
}
