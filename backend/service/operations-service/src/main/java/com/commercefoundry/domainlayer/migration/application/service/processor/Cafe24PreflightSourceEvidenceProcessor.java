package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobResultFile;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ProductPreflightProcessor.Reconciliation;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Plan;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.SourceRevision;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 요청자 범위를 확인한 Facade의 작업과 결과 메타데이터로 한정된 합성 입력을 검사한다. */
@Component
@RequiredArgsConstructor
public class Cafe24PreflightSourceEvidenceProcessor {

    private final Cafe24PreflightInputProcessor input;
    private final Cafe24ValidatedImportPlanProcessor plans;
    private final Cafe24ProductPreflightProcessor preflight;
    private final ObjectMapper mapper;

    public Snapshot snapshot(Job job, JobResultFile result) {
        if (job.status() != JobStatus.SUCCEEDED || job.attempt() < 1 || job.version() == null || job.version() < 0
            || result.jobId() != job.id() || result.attempt() != job.attempt() || result.state() != JobResultFile.State.AVAILABLE
            || result.id() < 1 || result.version() == null || result.version() < 0) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        var payload = Cafe24PreflightJobPayload.read(mapper, job.payloadJson());
        if (!payload.hasPairedV1() || job.requestedByMemberId() == null || payload.memberId() != job.requestedByMemberId()) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        return new Snapshot(new StoredRevision(job.id(), job.attempt(), job.version(), payload,
            new ResultRevision(result.id(), result.version(), result.sizeBytes(), result.eTag(), result.expiresAt())));
    }

    public void requireScope(Evidence evidence, long jobId, long requesterId) {
        if (evidence == null || evidence.snapshot.jobId() != jobId || evidence.snapshot.payload().memberId() != requesterId) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
    }

    public Evidence read(Snapshot snapshot, Evidence previous) {
        return verifySource(snapshot, previous, null).evidence();
    }

    public RecheckedPlan rebuildPlan(Snapshot snapshot, Evidence previous, PlanRecheck request) {
        if (request == null) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
        }
        Cafe24ValidatedImportPlanProcessor.requireApprovedInputs(request.approval, snapshot.stored.payload(), request.currentMappings);
        var checked = verifySource(snapshot, previous, request.approval.source());
        var plan = Cafe24ValidatedImportPlanProcessor.build(checked.evidence().revision, checked.reconciled(), request.currentMappings);
        return new RecheckedPlan(checked.evidence(), plan);
    }

    private VerifiedSource verifySource(Snapshot snapshot, Evidence previous, SourceRevision approvedSource) {
        var stored = snapshot.stored;
        if (previous != null && !previous.snapshot.equals(stored)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        var payload = stored.payload();
        requireReadable(payload);
        byte[] products = input.load(payload.memberId(), payload.product());
        byte[] skus = input.load(payload.memberId(), payload.sku());
        var revision = plans.sourceRevision(payload, products, skus);
        if (previous != null) {
            Cafe24ValidatedImportPlanProcessor.requireSameSource(previous.revision, revision);
        }
        if (approvedSource != null) {
            Cafe24ValidatedImportPlanProcessor.requireSameSource(approvedSource, revision);
        }
        var reconciled = preflight.reconcileImportable(payload.encoding().charset(), products, skus);
        return new VerifiedSource(new Evidence(stored, revision), reconciled);
    }

    public void requireUnchanged(Evidence checked, Snapshot after) {
        if (!checked.snapshot.equals(after.stored)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        requireReadable(after.stored.payload());
    }

    private void requireReadable(Cafe24PreflightJobPayload payload) {
        input.requireReadable(payload.product());
        input.requireReadable(payload.sku());
    }

    private record VerifiedSource(Evidence evidence, Reconciliation reconciled) {
    }

    private record StoredRevision(long jobId, int attempt, long version, Cafe24PreflightJobPayload payload, ResultRevision result) {
    }

    public static final class Snapshot {

        private final StoredRevision stored;

        private Snapshot(StoredRevision stored) {
            this.stored = stored;
        }

        @Override
        public String toString() {
            return "Snapshot[redacted]";
        }
    }

    private record ResultRevision(long fileId, long version, long sizeBytes, String eTag, Instant expiresAt) {
    }

    public static final class Evidence {

        private final StoredRevision snapshot;
        private final SourceRevision revision;

        private Evidence(StoredRevision snapshot, SourceRevision revision) {
            this.snapshot = snapshot;
            this.revision = revision;
        }

        boolean matchesSource(SourceRevision candidate) {
            return revision.equals(candidate);
        }

        @Override
        public String toString() {
            return "Evidence[redacted]";
        }
    }

    /** 이전 계획과 승인, 독립적으로 확보한 현재 매핑을 신뢰된 내부 호출자가 제공한다. */
    public static final class PlanRecheck {

        private final Plan previousPlan;
        private final Approval approval;
        private final Mappings currentMappings;

        PlanRecheck(Plan previousPlan, Approval approval, Mappings currentMappings) {
            this.previousPlan = previousPlan;
            this.approval = approval;
            this.currentMappings = currentMappings;
        }

        Plan previousPlan() {
            return previousPlan;
        }
    }

    /** 합성 계획을 다시 계산한 읽기 전용 결과다. 대상 선택 자격은 별도다. */
    public static final class RecheckedPlan {

        private final Evidence evidence;
        private final Plan plan;

        private RecheckedPlan(Evidence evidence, Plan plan) {
            this.evidence = evidence;
            this.plan = plan;
        }

        public Evidence evidence() {
            return evidence;
        }

        Plan plan() {
            return plan;
        }
    }
}
