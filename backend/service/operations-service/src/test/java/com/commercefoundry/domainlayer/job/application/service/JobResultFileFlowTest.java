package com.commercefoundry.domainlayer.job.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.job.adapter.out.persistence.repository.JobResultFileRepository;
import com.commercefoundry.domainlayer.job.application.command.JobAdminSearchCommand;
import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobResultFileRepositoryPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobResultStoragePort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultUploadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobRunProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobResultContent;
import com.commercefoundry.domainlayer.job.domain.model.JobResultFile;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.support.FakeJobResultStorage;
import com.commercefoundry.security.principal.AdminPermission;
import com.commercefoundry.security.principal.MemberRole;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 실제 H2 리포지토리·Spring 트랜잭션과 fake 오브젝트 저장소로 재생한다. */
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:result-file-flow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;"
        + "INIT=CREATE SCHEMA IF NOT EXISTS operations",
    "operations.jobs.worker.enabled=false",
    "operations.jobs.result-file.cleanup-initial-delay=1d",
    "operations.jobs.result-file.cleanup-delay=1d"
})
@ActiveProfiles("test")
class JobResultFileFlowTest {
    private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");
    private static final AtomicLong IDS = new AtomicLong(300_000);
    private static final String WORKER = "result-test-worker";
    private static final JobResultContent CONTENT = new JobResultContent("report.csv", "text/csv", new byte[] {1, 2, 3}, false);

    @Autowired private JobRepositoryPort jobs;
    @Autowired private JobResultFileRepositoryPort files;
    @Autowired private JobResultFileRepository rows;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean private JobResultFileProcessor processor;
    @Autowired private JobResultUploadProcessor upload;
    @Autowired private JobRunProcessor run;
    @Autowired private JobResultCleanupFacade cleanup;
    @Autowired private JobResultDownloadFacade download;
    @Autowired private JobAdminFacade admin;
    @Autowired private FakeJobResultStorage storage;
    @Autowired private MutableClock clock;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void reset() {
        rows.deleteAllInBatch();
        storage.reset();
        clock.now = NOW;
    }

    @Test
    void deleteSuccessWithDatabaseFailureIsRetriedFromLedger() {
        var file = available();
        clock.now = file.expiresAt();
        org.mockito.Mockito.doThrow(new IllegalStateException("database unavailable")).doCallRealMethod()
            .when(processor).recordDeletion(file.id(), true);
        cleanup.cleanup();
        assertThat(storage.objects).isEmpty();
        assertThat(files.findById(file.id()).orElseThrow().lastDeletedAt()).isNull();
        cleanup.cleanup();
        assertThat(storage.deletes).isEqualTo(2);
        assertThat(files.findById(file.id()).orElseThrow().lastDeletedAt()).isEqualTo(clock.now);
    }

    @Test
    void uploadThenSuccessCommitsAttachmentWithJob() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        assertThat(staged.state()).isEqualTo(JobResultFile.State.STAGED);
        var prepared = upload.upload(staged, CONTENT);
        assertThat(run.succeed(job.id(), WORKER, 1, "{\"rows\":1}", prepared)).isTrue();
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(processor.downloadable(job.id()).state()).isEqualTo(JobResultFile.State.AVAILABLE);
        var response = download.download(job.id(), 7L, AdminPermission.grantedTo(MemberRole.OWNER));
        assertThat(response.fileName()).isEqualTo("report.csv");
        assertThat(storage.attachmentFileName).isNull();
        assertThat(storage.ttl).isEqualTo(Duration.ofSeconds(60));
        assertThat(response.toString()).doesNotContain("signature", "SECRET");
    }

    @Test
    void cafe24PreflightResultIsRequesterOnlyAndExpiresAfterOneHour() {
        String type = JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT;
        Job job = running(type, 7L);
        Job otherJob = running(type, 8L);
        var content = new JobResultContent("stored-name.json", "application/json",
            "{\"inspectedRows\":1}".getBytes(StandardCharsets.UTF_8), true);
        var staged = processor.reserve(job.id(), WORKER, 1, content);
        assertThat(run.succeed(job.id(), WORKER, 1, null, upload.upload(staged, content))).isTrue();
        var file = processor.downloadable(job.id());
        assertThat(file.expiresAt()).isEqualTo(NOW.plus(Duration.ofHours(1)));

        var permissions = Set.of(AdminPermission.REPORT_READ, AdminPermission.CATALOG_READ);
        var reportOnly = Set.of(AdminPermission.REPORT_READ);
        var search = new JobAdminSearchCommand(null, type, 0, 1);
        var callerPage = admin.getJobs(search, 7L, permissions);
        assertThat(callerPage.totalElements()).isOne();
        assertThat(callerPage.contents()).extracting(item -> item.jobId()).containsExactly(Long.toString(job.id()));
        assertThat(admin.getJobs(search, 8L, permissions).contents()).extracting(item -> item.jobId()).containsExactly(Long.toString(otherJob.id()));
        assertThat(admin.getJobs(search, 9L, permissions).totalElements()).isZero();
        assertThat(admin.getJobs(search, 7L, reportOnly).totalElements()).isZero();
        assertThat(admin.getJob(job.id(), 7L, permissions).jobId()).isEqualTo(Long.toString(job.id()));
        assertThatThrownBy(() -> admin.getJob(job.id(), 9L, permissions))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThatThrownBy(() -> download.download(job.id(), 9L, permissions))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThatThrownBy(() -> download.download(job.id(), 7L, reportOnly))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.NOT_FOUND_JOB));
        assertThat(storage.ttl).isNull();
        assertThat(download.download(job.id(), 7L, permissions).fileName()).isEqualTo("cafe24-product-preflight.json");
        assertThat(storage.attachmentFileName).isEqualTo("cafe24-product-preflight.json");
        assertThat(storage.ttl).isEqualTo(Duration.ofSeconds(60));

        clock.now = file.expiresAt();
        assertThatThrownBy(() -> download.download(job.id(), 7L, permissions))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
    }

    @Test
    void failedConfirmationRollsBackJobSuccess() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        var prepared = upload.upload(staged, CONTENT);
        tx().executeWithoutResult(status -> files.update(stagedWithVersion(staged).retire(NOW.plus(Duration.ofMinutes(11)))));
        assertThatThrownBy(() -> run.succeed(job.id(), WORKER, 1, "{}", prepared)).isInstanceOf(JobException.class);
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.RUNNING);
        assertThat(files.findById(staged.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.RETIRED);
    }

    @Test
    void lostLeaseOrAttemptCannotAttach() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        var prepared = upload.upload(staged, CONTENT);
        assertThat(run.succeed(job.id(), WORKER, 2, "{}", prepared)).isFalse();
        clock.now = NOW.plus(Duration.ofMinutes(6));
        assertThat(run.succeed(job.id(), WORKER, 1, "{}", prepared)).isFalse();
        assertThat(files.findById(staged.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.STAGED);
        assertThatThrownBy(() -> processor.reserve(job.id(), WORKER, 1, CONTENT)).isInstanceOf(JobException.class);
    }

    @Test
    void oversizedJsonFailsJobWithoutPublishingAttachment() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        var prepared = upload.upload(staged, CONTENT);
        assertThat(run.succeed(job.id(), WORKER, 1, "x".repeat(65_537), prepared)).isTrue();
        assertThat(jobs.findById(job.id()).orElseThrow().status()).isEqualTo(JobStatus.FAILED);
        assertThat(files.findById(staged.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.STAGED);
    }

    @Test
    void putAndHeadFailureRemainRecoverableAndLatePutIsDeletedAgain() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        storage.failPut = true;
        assertThatThrownBy(() -> upload.upload(staged, CONTENT)).isInstanceOf(RuntimeException.class);
        storage.failPut = false;
        storage.failHead = true;
        assertThatThrownBy(() -> upload.upload(staged, CONTENT)).isInstanceOf(RuntimeException.class);
        storage.failHead = false;
        clock.now = NOW.plus(Duration.ofMinutes(11));
        cleanup.cleanup();
        assertThat(storage.objects).isEmpty();
        assertThat(files.findById(staged.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.RETIRED);
        storage.put(staged.objectKey(), CONTENT);
        clock.now = clock.now.plus(Duration.ofHours(1));
        cleanup.cleanup();
        assertThat(storage.objects).isEmpty();
        assertThat(storage.deletes).isEqualTo(2);
        assertThat(files.findById(staged.id())).isPresent();
    }

    @Test
    void availableExpiresAndDeleteFailureRetries() {
        var file = available();
        clock.now = file.expiresAt();
        assertThatThrownBy(() -> download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER))).isInstanceOfSatisfying(JobException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
        storage.failDelete = true;
        cleanup.cleanup();
        assertThat(storage.objects).isNotEmpty();
        assertThat(files.findById(file.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.RETIRED);
        storage.failDelete = false;
        clock.now = clock.now.plusSeconds(30);
        cleanup.cleanup();
        cleanup.cleanup();
        assertThat(storage.objects).isEmpty();
        assertThat(storage.deletes).isEqualTo(2);
        assertThatThrownBy(() -> download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER))).isInstanceOfSatisfying(JobException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
    }

    @Test
    void cleanupSkipsDisabledStorage() {
        var file = available();
        storage.enabled = false;
        clock.now = file.expiresAt();
        cleanup.cleanup();
        assertThat(storage.deletes).isZero();
        assertThat(files.findById(file.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.AVAILABLE);
    }

    @Test
    void headIdentityAndTtlBoundariesAreValidated() {
        var file = available();
        storage.objects.put(file.objectKey(), new JobResultStoragePort.Metadata(file.sizeBytes(), file.contentType(), "changed"));
        assertThatThrownBy(() -> download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER))).isInstanceOf(JobException.class);
        storage.objects.put(file.objectKey(), new JobResultStoragePort.Metadata(file.sizeBytes(), file.contentType(), file.eTag()));
        clock.now = file.expiresAt().minusMillis(1_900);
        assertThat(download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER)).expiresAt()).isEqualTo(clock.now.plusSeconds(1));
        assertThat(storage.ttl).isEqualTo(Duration.ofSeconds(1));
        clock.now = file.expiresAt().minusMillis(999);
        assertThatThrownBy(() -> download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER))).isInstanceOf(JobException.class);
        clock.now = file.expiresAt().minusSeconds(60);
        storage.extraExpiry = Duration.ofSeconds(1);
        assertThatThrownBy(() -> download.download(file.jobId(), 7L, AdminPermission.grantedTo(MemberRole.OWNER))).isInstanceOf(JobException.class);
    }

    @Test
    void dueQueryUsesTimeAndIdKeysetAndVersionsRejectStaleWrites() {
        var first = processor.reserve(running().id(), WORKER, 1, CONTENT);
        var second = processor.reserve(running().id(), WORKER, 1, CONTENT);
        clock.now = NOW.plus(Duration.ofMinutes(10));
        var batch = processor.findDue(clock.now, Instant.EPOCH, 0, 1);
        assertThat(batch).hasSize(1);
        assertThat(processor.findDue(clock.now, batch.getFirst().nextDeleteAt(), batch.getFirst().id(), 1)).hasSize(1);
        var old = files.findById(first.id()).orElseThrow();
        processor.retire(first.id());
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> files.update(old.available("old", NOW))))
            .isInstanceOf(JobException.class);
        assertThat(processor.findDue(clock.now, Instant.EPOCH, 0, 100)).extracting(JobResultFile::id).contains(first.id(), second.id());
    }

    @Test
    void releasedAttemptCanReserveNewGenerationAndOldWorkerCannotFinish() {
        Job job = tx().execute(status -> {
            var registered = jobs.insert(Job.register(IDS.incrementAndGet(), "RESULT_TEST", "{}", null, null, 0, clock.instant(), 1));
            return jobs.update(registered.claim(WORKER, clock.instant(), Duration.ofMinutes(5)));
        });
        var old = processor.reserve(job.id(), WORKER, 1, CONTENT);
        var oldPrepared = upload.upload(old, CONTENT);
        run.release(job.id(), WORKER, 1);
        String nextWorker = "replacement-worker";
        tx().executeWithoutResult(status -> jobs.update(jobs.findById(job.id()).orElseThrow().claim(nextWorker, clock.instant(), Duration.ofMinutes(5))));
        var replacement = processor.reserve(job.id(), nextWorker, 1, CONTENT);
        var prepared = upload.upload(replacement, CONTENT);
        assertThat(replacement.objectKey()).isNotEqualTo(old.objectKey());
        assertThat(run.succeed(job.id(), WORKER, 1, "{}", oldPrepared)).isFalse();
        assertThat(run.succeed(job.id(), nextWorker, 1, "{}", prepared)).isTrue();
        assertThat(processor.downloadable(job.id()).id()).isEqualTo(replacement.id());
        clock.now = NOW.plus(Duration.ofMinutes(11));
        cleanup.cleanup();
        assertThat(files.findById(old.id()).orElseThrow().state()).isEqualTo(JobResultFile.State.RETIRED);
        assertThat(storage.objects).containsOnlyKeys(replacement.objectKey());
    }

    private JobResultFile stagedWithVersion(JobResultFile file) { return files.findById(file.id()).orElseThrow(); }

    private JobResultFile available() {
        Job job = running();
        var staged = processor.reserve(job.id(), WORKER, 1, CONTENT);
        run.succeed(job.id(), WORKER, 1, "{}", upload.upload(staged, CONTENT));
        return processor.downloadable(job.id());
    }

    private Job running() {
        return running("RESULT_TEST", null);
    }

    private Job running(String type, Long memberId) {
        return tx().execute(status -> {
            var registered = jobs.insert(Job.register(IDS.incrementAndGet(), type, "{}", null, memberId, 0, clock.instant(), 3));
            return jobs.update(registered.claim(WORKER, clock.instant(), Duration.ofMinutes(5)));
        });
    }

    private TransactionTemplate tx() { return new TransactionTemplate(transactionManager); }

    static class MutableClock extends Clock {
        Instant now = NOW;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @TestConfiguration
    static class Config {
        @Bean com.commercefoundry.domainlayer.job.domain.model.JobHandler resultHandler() {
            return com.commercefoundry.domainlayer.job.support.JobFixtures.handler("RESULT_TEST");
        }
        @Bean @Primary MutableClock resultClock() { return new MutableClock(); }
        @Bean @Primary FakeJobResultStorage resultStorage(MutableClock clock) { return new FakeJobResultStorage(clock); }
    }
}
