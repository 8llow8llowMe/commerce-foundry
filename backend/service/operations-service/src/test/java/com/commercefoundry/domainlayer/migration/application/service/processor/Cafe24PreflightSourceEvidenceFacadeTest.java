package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightInputProcessor.MAX_BYTES;
import static com.commercefoundry.security.principal.AdminPermission.CATALOG_MANAGE;
import static com.commercefoundry.security.principal.AdminPermission.CATALOG_READ;
import static com.commercefoundry.security.principal.AdminPermission.REPORT_READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.job.application.exception.JobErrorCode;
import com.commercefoundry.domainlayer.job.application.exception.JobException;
import com.commercefoundry.domainlayer.job.application.port.out.JobRepositoryPort;
import com.commercefoundry.domainlayer.job.application.port.out.JobResultFileRepositoryPort;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobResultFileProcessor;
import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobResultFile;
import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24TargetCategoryQueryPort;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24PreflightSourceEvidenceFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Manifest;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Snapshot;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.PlanRecheck;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.security.principal.AdminPermission;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class Cafe24PreflightSourceEvidenceFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-08T02:00:00Z");
    private static final Instant RESULT_EXPIRY = NOW.plusSeconds(60);
    private static final long JOB_ID = 120;
    private static final long REQUESTER = 47;
    private static final int ATTEMPT = 2;
    private static final long JOB_VERSION = 9;
    private static final long RESULT_ID = 140;
    private static final long RESULT_VERSION = 3;
    private static final String TYPE = JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT;
    private static final Set<AdminPermission> READ = Set.of(CATALOG_READ, REPORT_READ);
    private static final UUID PRODUCT_ID = sourceId(NOW.minus(1, ChronoUnit.HOURS));
    private static final UUID SKU_ID = sourceId(NOW.minus(2, ChronoUnit.HOURS));
    private static final String PRODUCT_TAG = "\"synthetic-product-tag\"";
    private static final String SKU_TAG = "\"synthetic-sku-tag\"";
    private static final String RESULT_TAG = "\"synthetic-result-tag\"";
    private static final String PRODUCT_HEADER = "productCode,name,salePrice,listPrice\n";
    private static final String SKU_HEADER = "productCode,skuCode,색상,크기,priceDelta,saleStatus\n";
    private static final String PRODUCTS = PRODUCT_HEADER + "P00000001,합성 상품,39000,35000\n";
    private static final String SKUS = SKU_HEADER + "P00000001,SYN-A1,파랑,소,-2000,ON_SALE\n";

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Clock clock = mock(Clock.class);
    private final JobRepositoryPort jobs = mock(JobRepositoryPort.class);
    private final JobResultFileRepositoryPort files = mock(JobResultFileRepositoryPort.class);
    private final Cafe24PreflightSourcePort storage = mock(Cafe24PreflightSourcePort.class);
    private final Cafe24TargetCategoryQueryPort categories = mock(Cafe24TargetCategoryQueryPort.class);
    private final DataSourceTransactionManager transactions = new DataSourceTransactionManager(
        new DriverManagerDataSource("jdbc:h2:mem:cafe24-source-evidence", "sa", ""));
    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final AtomicReference<Job> job = new AtomicReference<>();
    private final AtomicReference<JobResultFile> attachment = new AtomicReference<>();
    private final AtomicReference<JobResultFile> confirmed = new AtomicReference<>();
    private Cafe24ValidatedImportPlanProcessor plans;
    private Cafe24PreflightSourceEvidenceFacade facade;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenAnswer(invocation -> now.get());
        when(jobs.findById(JOB_ID)).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
                .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
            return Optional.ofNullable(job.get());
        });
        when(files.findByJobIdAndAttempt(eq(JOB_ID), anyInt())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
            return Optional.ofNullable(attachment.get()).filter(file -> file.attempt() == invocation.<Integer>getArgument(1));
        });
        when(files.findConfirmedByJobIdAndAttempt(eq(JOB_ID), anyInt())).thenAnswer(invocation -> Optional.ofNullable(confirmed.get())
            .filter(file -> file.attempt() == invocation.<Integer>getArgument(1)));
        var input = new Cafe24PreflightInputProcessor(storage, clock);
        var preflight = new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader());
        plans = new Cafe24ValidatedImportPlanProcessor(input, preflight);
        var results = new JobResultFileProcessor(jobs, files, null, null, clock);
        facade = new Cafe24PreflightSourceEvidenceFacade(new JobContextReadProcessor(jobs), results,
            new Cafe24PreflightSourceEvidenceProcessor(input, plans, preflight, mapper),
            new Cafe24TargetCategoryProcessor(categories), transactions);
        job.set(succeeded(payload(REQUESTER, PRODUCTS, SKUS)));
        attachment.set(result(RESULT_ID, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
        source(PRODUCT_ID, PRODUCT_TAG, PRODUCTS);
        source(SKU_ID, SKU_TAG, SKUS);
    }

    @Test
    void capturesRedactedEvidenceAndRechecksEachScopedSourceOnce() {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        facade.recheck(JOB_ID, REQUESTER, READ, previous);

        assertThat(previous.toString()).isEqualTo("Evidence[redacted]");
        verify(storage, times(2)).read(REQUESTER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
        verify(storage, times(2)).read(REQUESTER, SKU_ID, MAX_BYTES, SKU_TAG);
        verifyNoMoreInteractions(storage);
        verify(files, times(4)).findByJobIdAndAttempt(JOB_ID, ATTEMPT);
    }

    @Test
    void rejectsForeignEvidenceForTheSameSourcesAndRepeatedPlanChecksOnlyRead() {
        long otherJobId = JOB_ID + 1;
        var other = job(otherJobId, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION, job.get().payloadJson());
        when(jobs.findById(otherJobId)).thenReturn(Optional.of(other));
        when(files.findByJobIdAndAttempt(otherJobId, ATTEMPT)).thenReturn(Optional.of(
            resultFor(otherJobId, RESULT_ID + 1, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE)));
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        var otherEvidence = facade.read(otherJobId, REQUESTER, READ);
        var request = approvedPlanRequest();
        clearInvocations(jobs, files, storage);

        assertMigrationError(() -> facade.recheckPlan(otherJobId, REQUESTER, READ, previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> facade.recheckPlan(JOB_ID, REQUESTER, READ, otherEvidence, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(jobs, files, storage, categories);

        when(categories.findExistingCategoryIds(List.of(44L))).thenReturn(Set.of(44L));
        var first = facade.recheckPlan(JOB_ID, REQUESTER, READ, previous, request);
        var retry = facade.recheckPlan(JOB_ID, REQUESTER, READ, previous, request);

        assertThat(first.plan()).isEqualTo(request.previousPlan());
        assertThat(retry.plan()).isEqualTo(first.plan());
        assertThat(retry.evidence()).isNotSameAs(first.evidence());
        verify(jobs, times(12)).findById(JOB_ID);
        verify(files, times(6)).findByJobIdAndAttempt(JOB_ID, ATTEMPT);
        verify(storage, times(2)).read(REQUESTER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
        verify(storage, times(2)).read(REQUESTER, SKU_ID, MAX_BYTES, SKU_TAG);
        verify(categories, times(2)).findExistingCategoryIds(List.of(44L));
        verifyNoMoreInteractions(jobs, files, storage, categories);
    }

    @Test
    void requiresBothReadPermissionsBeforeAnyLookupAndIgnoresManageAsASubstitute() {
        for (Set<AdminPermission> permissions : List.of(Set.of(CATALOG_READ), Set.of(REPORT_READ), Set.of(CATALOG_MANAGE, REPORT_READ))) {
            assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, permissions), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        }
        verifyNoInteractions(jobs, files, storage);
    }

    @Test
    void recheckRequiresCurrentPermissionAndTheSameScopeBeforeAnyLookup() {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        clearInvocations(jobs, files, storage);

        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, Set.of(REPORT_READ), previous), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        assertMigrationError(() -> facade.recheck(JOB_ID + 1, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER + 1, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, null), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(jobs, files, storage);
    }

    @Test
    void hidesMissingWrongTypeWrongOwnerAndMismatchedJobIdentity() {
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER + 1, READ), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        var payload = mapper.writeValueAsString(payload(REQUESTER, PRODUCTS, SKUS));
        job.set(job(JOB_ID, JobRequesterAccess.REORDER_EXPLANATION, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION, payload));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        job.set(job(JOB_ID + 1, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION, payload));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        job.set(null);
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        verifyNoInteractions(files, storage);
    }

    @ParameterizedTest
    @EnumSource(value = JobStatus.class, names = "SUCCEEDED", mode = EnumSource.Mode.EXCLUDE)
    void refusesJobsThatDidNotSucceed(JobStatus status) {
        var payload = mapper.writeValueAsString(payload(REQUESTER, PRODUCTS, SKUS));
        job.set(job(JOB_ID, TYPE, status, REQUESTER, ATTEMPT, JOB_VERSION, payload));

        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ), JobErrorCode.NOT_FOUND_RESULT_FILE);
        verifyNoInteractions(storage);
    }

    @Test
    void failsClosedOnMissingPersistedJobVersionAndWrongResultJob() {
        var payload = mapper.writeValueAsString(payload(REQUESTER, PRODUCTS, SKUS));
        job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, null, payload));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.IMPORT_PLAN_STALE);

        job.set(succeeded(payload(REQUESTER, PRODUCTS, SKUS)));
        attachment.set(new JobResultFile(RESULT_ID, JOB_ID + 1, ATTEMPT, "synthetic-worker", "private/result", "synthetic.json", "application/json",
            51, RESULT_TAG, true, JobResultFile.State.AVAILABLE, RESULT_EXPIRY, RESULT_EXPIRY, RESULT_EXPIRY, 0, null, RESULT_VERSION));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(storage);
    }

    @Test
    void rejectsLegacyUnsupportedMalformedAndWrongMemberManifestsBeforeSourceIo() {
        var paired = payload(REQUESTER, PRODUCTS, SKUS);
        var product = paired.product();
        var sku = paired.sku();
        for (var invalid : List.of(
            new Cafe24PreflightJobPayload(REQUESTER, product.sourceId(), paired.encoding(), product.contentLength().longValue(), product.eTag()),
            payload(REQUESTER + 1, PRODUCTS, SKUS))) {
            job.set(succeeded(invalid));
            assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        for (var invalid : List.of(new Manifest(2, product, sku), new Manifest(1, product, product), new Manifest(1, product, null))) {
            job.set(succeeded(new Cafe24PreflightJobPayload(REQUESTER, null, paired.encoding(), null, null, invalid)));
            assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION, "{"));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.REGISTER_UNAVAILABLE);
        verifyNoInteractions(storage);
    }

    @Test
    void refusesAnExpiredUnavailableOrDifferentAttemptResultBeforeSourceIo() {
        now.set(RESULT_EXPIRY);
        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ), JobErrorCode.RESULT_FILE_EXPIRED);

        now.set(NOW);
        attachment.set(result(RESULT_ID, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.STAGED));
        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ), JobErrorCode.NOT_FOUND_RESULT_FILE);

        attachment.set(result(RESULT_ID, ATTEMPT - 1, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ), JobErrorCode.NOT_FOUND_RESULT_FILE);
        verifyNoInteractions(storage);
    }

    @Test
    void checksBothSourceMetadataBeforeEitherGet() {
        var paired = payload(REQUESTER, PRODUCTS, SKUS);
        setSku(paired, new Snapshot(sourceId(NOW.minus(24, ChronoUnit.HOURS)), paired.sku().contentLength(), SKU_TAG));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.SOURCE_EXPIRED);
        setSku(paired, new Snapshot(SKU_ID, (long) MAX_BYTES + 1, SKU_TAG));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.SOURCE_SIZE_INVALID);
        setSku(paired, new Snapshot(SKU_ID, paired.sku().contentLength(), "W/" + SKU_TAG));
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.REGISTER_UNAVAILABLE);
        verifyNoInteractions(storage);
    }

    @Test
    void requiresFreshSourceEvenWhenTheLastGetCrossesItsTtl() {
        var paired = payload(REQUESTER, PRODUCTS, SKUS);
        UUID nearExpiry = sourceId(NOW.minus(24, ChronoUnit.HOURS).plusSeconds(1));
        setSku(paired, new Snapshot(nearExpiry, paired.sku().contentLength(), SKU_TAG));
        doAnswer(invocation -> {
            now.set(NOW.plusSeconds(1));
            return bytes(SKUS);
        }).when(storage).read(REQUESTER, nearExpiry, MAX_BYTES, SKU_TAG);

        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.SOURCE_EXPIRED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesBytesFromEitherFileThatChangeUnderTheSameTagAndSize(boolean product) {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        if (product) {
            source(PRODUCT_ID, PRODUCT_TAG, PRODUCTS.replace("39000", "38000"));
        } else {
            source(SKU_ID, SKU_TAG, SKUS.replace("SYN-A1", "SYN-B1"));
        }

        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesAnInvalidHeaderUnderTheSameReferenceTagAndSize(boolean product) {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        String contents = product ? PRODUCTS : SKUS;
        String invalid = product ? contents.replace("salePrice,", "salePrize,") : contents.replace("skuCode,", "skuNode,");
        assertThat(bytes(invalid)).hasSameSizeAs(bytes(contents));
        source(product ? PRODUCT_ID : SKU_ID, product ? PRODUCT_TAG : SKU_TAG, invalid);

        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.SOURCE_COLUMN_MISSING);
    }

    @Test
    void refusesSourceSizeChangesAndPropagatesAConditionalGetRejection() {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        source(SKU_ID, SKU_TAG, SKUS + "\n");
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.SOURCE_CHANGED);

        doThrow(new MigrationException(MigrationErrorCode.SOURCE_CHANGED)).when(storage).read(REQUESTER, SKU_ID, MAX_BYTES, SKU_TAG);
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.SOURCE_CHANGED);
    }

    @Test
    void refusesEmptyAndRejectedReconciliationsDespiteSucceededStatus() {
        for (var fixture : List.of(
            List.of(PRODUCT_HEADER, SKU_HEADER), List.of(PRODUCTS.replace("39000", "invalid"), SKUS),
            List.of(PRODUCTS, SKUS.replace("ON_SALE", "invalid")))) {
            job.set(succeeded(payload(REQUESTER, fixture.getFirst(), fixture.getLast())));
            source(PRODUCT_ID, PRODUCT_TAG, fixture.getFirst());
            source(SKU_ID, SKU_TAG, fixture.getLast());

            assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.IMPORT_PLAN_REJECTED);
        }
    }

    @Test
    void rejectsAChangedJobAttemptVersionManifestOrResultBeforeRecheckGets() {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        clearInvocations(storage);
        var paired = payload(REQUESTER, PRODUCTS, SKUS);
        var json = mapper.writeValueAsString(paired);

        job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION + 1, json));
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);

        job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT + 1, JOB_VERSION, json));
        attachment.set(result(RESULT_ID, ATTEMPT + 1, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);

        attachment.set(result(RESULT_ID, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
        setSku(paired, new Snapshot(SKU_ID, paired.sku().contentLength(), "\"changed-tag\""));
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);

        job.set(succeeded(paired));
        attachment.set(result(RESULT_ID, ATTEMPT, RESULT_VERSION + 1, RESULT_TAG, JobResultFile.State.AVAILABLE));
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(storage);
    }

    @Test
    void observesResultExpiryAtTheEndOfSourceIo() {
        sourceWithAction(() -> now.set(RESULT_EXPIRY));

        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ), JobErrorCode.RESULT_FILE_EXPIRED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesAResultRemovedDuringSourceIo(boolean retired) {
        sourceWithAction(() -> {
            if (retired) {
                confirmed.set(result(RESULT_ID, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.RETIRED));
            }
            attachment.set(null);
        });

        assertJobError(() -> facade.read(JOB_ID, REQUESTER, READ),
            retired ? JobErrorCode.RESULT_FILE_EXPIRED : JobErrorCode.NOT_FOUND_RESULT_FILE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesJobOrResultReplacementDuringSourceIo(boolean replaceJob) {
        sourceWithAction(() -> {
            if (replaceJob) {
                job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION + 1, job.get().payloadJson()));
            } else {
                attachment.set(result(RESULT_ID + 1, ATTEMPT, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
            }
        });

        assertMigrationError(() -> facade.read(JOB_ID, REQUESTER, READ), MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @Test
    void refusesAnOldPlanWhenTheCurrentAttemptAndAttachmentAdvanceDuringProductLookup() {
        var previous = facade.read(JOB_ID, REQUESTER, READ);
        var request = approvedPlanRequest();
        when(categories.findExistingCategoryIds(List.of(44L))).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            job.set(job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT + 1, JOB_VERSION + 1, job.get().payloadJson()));
            attachment.set(result(RESULT_ID + 1, ATTEMPT + 1, RESULT_VERSION, RESULT_TAG, JobResultFile.State.AVAILABLE));
            return Set.of(44L);
        });
        clearInvocations(files, storage);

        assertMigrationError(() -> facade.recheckPlan(JOB_ID, REQUESTER, READ, previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);

        verify(files, times(2)).findByJobIdAndAttempt(JOB_ID, ATTEMPT);
        verify(files).findByJobIdAndAttempt(JOB_ID, ATTEMPT + 1);
        verify(storage).read(REQUESTER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
        verify(storage).read(REQUESTER, SKU_ID, MAX_BYTES, SKU_TAG);
        verify(categories).findExistingCategoryIds(List.of(44L));
        verifyNoMoreInteractions(files, storage, categories);

        clearInvocations(storage);
        assertMigrationError(() -> facade.recheck(JOB_ID, REQUESTER, READ, previous), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(storage);

        var current = facade.read(JOB_ID, REQUESTER, READ);
        facade.recheck(JOB_ID, REQUESTER, READ, current);
    }

    @Test
    void refusesToRunSourceIoInACallerTransaction() {
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            assertThatThrownBy(() -> facade.read(JOB_ID, REQUESTER, READ)).isInstanceOf(IllegalTransactionStateException.class));
        verifyNoInteractions(jobs, files, storage);
    }

    private PlanRecheck approvedPlanRequest() {
        var source = payload(REQUESTER, PRODUCTS, SKUS);
        var mappings = new Mappings(1, 1, Map.of("P00000001", "SYN-CATEGORY"), Map.of("SYN-CATEGORY", 44L),
            Map.of("P00000001", new ImageMapping(Set.of(), Map.of())));
        var approval = new Approval(plans.sourceRevision(source, bytes(PRODUCTS), bytes(SKUS)), mappings);
        return new PlanRecheck(plans.assemble(approval, source, bytes(PRODUCTS), bytes(SKUS), mappings), approval, mappings);
    }

    private void setSku(Cafe24PreflightJobPayload paired, Snapshot sku) {
        job.set(succeeded(Cafe24PreflightJobPayload.paired(paired.memberId(), paired.encoding(), paired.product(), sku)));
    }

    private void source(UUID sourceId, String tag, String contents) {
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return bytes(contents);
        }).when(storage).read(REQUESTER, sourceId, MAX_BYTES, tag);
    }

    private void sourceWithAction(Runnable duringGet) {
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            duringGet.run();
            return bytes(SKUS);
        }).when(storage).read(REQUESTER, SKU_ID, MAX_BYTES, SKU_TAG);
    }

    private Job succeeded(Cafe24PreflightJobPayload payload) {
        return job(JOB_ID, TYPE, JobStatus.SUCCEEDED, REQUESTER, ATTEMPT, JOB_VERSION, mapper.writeValueAsString(payload));
    }

    private static Job job(long id, String type, JobStatus status, Long requester, int attempt, Long version, String payload) {
        return new Job(id, type, status, 0, payload, null, requester, NOW, attempt, 3, status == JobStatus.QUEUED ? null : "synthetic-worker",
            status == JobStatus.RUNNING ? RESULT_EXPIRY : null, NOW, status.isFinished() ? NOW : null, null, null, false, null,
            "{\"reportedRejectedRows\":0}", null, null, version);
    }

    private static JobResultFile result(long id, int attempt, long version, String tag, JobResultFile.State state) {
        return resultFor(JOB_ID, id, attempt, version, tag, state);
    }

    private static JobResultFile resultFor(long jobId, long id, int attempt, long version, String tag, JobResultFile.State state) {
        return new JobResultFile(id, jobId, attempt, "synthetic-worker", "private/result", "synthetic.json", "application/json",
            51, tag, true, state, RESULT_EXPIRY, RESULT_EXPIRY, RESULT_EXPIRY, 0, null, version);
    }

    private static Cafe24PreflightJobPayload payload(long requester, String products, String skus) {
        return Cafe24PreflightJobPayload.paired(requester, Cafe24PreflightEncoding.UTF_8,
            new Snapshot(PRODUCT_ID, (long) bytes(products).length, PRODUCT_TAG), new Snapshot(SKU_ID, (long) bytes(skus).length, SKU_TAG));
    }

    private static UUID sourceId(Instant time) {
        return new UUID((time.toEpochMilli() << 16) | 0x7000L, Long.MIN_VALUE | 1L);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static void assertMigrationError(Runnable action, MigrationErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(MigrationException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(expected);
            assertThat(error.getMessage()).isEqualTo(expected.getMessage());
            assertThat(error.getCause()).isNull();
        });
    }

    private static void assertJobError(Runnable action, JobErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));
    }
}
