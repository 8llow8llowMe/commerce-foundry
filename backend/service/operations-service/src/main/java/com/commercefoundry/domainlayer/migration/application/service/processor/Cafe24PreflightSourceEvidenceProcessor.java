package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobResultFile;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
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
        var stored = snapshot.stored;
        if (previous != null && !previous.snapshot.equals(stored)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        var payload = stored.payload();
        requireReadable(payload);
        byte[] products = input.load(payload.memberId(), payload.product());
        byte[] skus = input.load(payload.memberId(), payload.sku());
        var revision = plans.sourceRevision(payload, products, skus);
        if (previous != null && !previous.revision.equals(revision)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        preflight.reconcileImportable(payload.encoding().charset(), products, skus);
        return new Evidence(stored, revision);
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
}
