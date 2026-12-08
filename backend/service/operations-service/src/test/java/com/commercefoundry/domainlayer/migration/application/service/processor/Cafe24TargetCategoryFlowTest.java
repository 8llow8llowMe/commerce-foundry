package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightInputProcessor.MAX_BYTES;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryStatus.EXISTS_VISIBILITY_UNVERIFIED;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryStatus.MISSING;
import static com.commercefoundry.security.principal.AdminPermission.CATALOG_READ;
import static com.commercefoundry.security.principal.AdminPermission.REPORT_READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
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
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Snapshot;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryFact;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.TargetReferences;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Plan;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.security.principal.AdminPermission;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

class Cafe24TargetCategoryFlowTest {

    private static final Instant NOW = Instant.parse("2026-12-08T02:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(60);
    private static final long JOB_ID = 120;
    private static final long OWNER = 47;
    private static final Set<AdminPermission> READ = Set.of(CATALOG_READ, REPORT_READ);
    private static final UUID PRODUCT_ID = sourceId(1);
    private static final UUID SKU_ID = sourceId(2);
    private static final String PRODUCT_TAG = "\"synthetic-product-tag\"";
    private static final String SKU_TAG = "\"synthetic-sku-tag\"";
    private static final String PRODUCTS = """
        productCode,name,salePrice
        P00000001,합성 상품 A,39000
        P00000002,합성 상품 B,20000
        P00000003,합성 상품 C,20000
        P00000004,합성 상품 D,20000
        """;
    private static final String SKUS = """
        productCode,skuCode,색상,크기,priceDelta,saleStatus
        P00000001,SYN-A,파랑,소,0,ON_SALE
        P00000002,SYN-B,파랑,소,0,ON_SALE
        P00000003,SYN-C,파랑,소,0,ON_SALE
        P00000004,SYN-D,파랑,소,0,ON_SALE
        """;
    private static final Map<String, String> PRODUCT_CODES = Map.of(
        "P00000001", "SYN-SHIRT", "P00000002", "SYN-COAT", "P00000003", "SYN-SHIRT", "P00000004", "SYN-HAT");
    private static final Map<String, Long> CATEGORY_IDS = Map.of("SYN-SHIRT", 44L, "SYN-COAT", 42L, "SYN-HAT", 43L);
    private static final ImageMapping NO_IMAGES = new ImageMapping(Set.of(), Map.of());
    private static final Map<String, ImageMapping> NO_PRODUCT_IMAGES = Map.of(
        "P00000001", NO_IMAGES, "P00000002", NO_IMAGES, "P00000003", NO_IMAGES, "P00000004", NO_IMAGES);

    private final Clock clock = mock(Clock.class);
    private final JobRepositoryPort jobs = mock(JobRepositoryPort.class);
    private final JobResultFileRepositoryPort attachments = mock(JobResultFileRepositoryPort.class);
    private final Cafe24PreflightSourcePort storage = mock(Cafe24PreflightSourcePort.class);
    private final Cafe24TargetCategoryQueryPort categories = mock(Cafe24TargetCategoryQueryPort.class);
    private final Cafe24PreflightJobPayload source = Cafe24PreflightJobPayload.paired(OWNER, Cafe24PreflightEncoding.UTF_8,
        new Snapshot(PRODUCT_ID, (long) bytes(PRODUCTS).length, PRODUCT_TAG), new Snapshot(SKU_ID, (long) bytes(SKUS).length, SKU_TAG));
    private final Cafe24ProductPreflightProcessor preflight = new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader());
    private final Cafe24PreflightInputProcessor input = new Cafe24PreflightInputProcessor(storage, clock);
    private final Cafe24ValidatedImportPlanProcessor planner = new Cafe24ValidatedImportPlanProcessor(input, preflight);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Cafe24PreflightSourceEvidenceFacade facade = new Cafe24PreflightSourceEvidenceFacade(new JobContextReadProcessor(jobs),
        new JobResultFileProcessor(jobs, attachments, null, null, clock), new Cafe24PreflightSourceEvidenceProcessor(input, planner, preflight, mapper),
        new Cafe24TargetCategoryProcessor(categories), new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:cafe24-target-categories", "sa", "")));

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(jobs.findById(JOB_ID)).thenReturn(Optional.of(new Job(JOB_ID, JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT,
            JobStatus.SUCCEEDED, 0, mapper.writeValueAsString(source), null, OWNER, NOW, 2, 3, "synthetic-worker", null, NOW, NOW,
            null, null, false, null, null, null, null, 9L)));
        when(attachments.findByJobIdAndAttempt(JOB_ID, 2)).thenReturn(Optional.of(result(3)));
        when(storage.read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG)).thenReturn(bytes(PRODUCTS));
        when(storage.read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG)).thenReturn(bytes(SKUS));
    }

    @Test
    void checksFreshEvidenceAndReportsOnlyDistinctExistenceFactsWithoutChangingThePlan() {
        var plan = plan(7, 8, CATEGORY_IDS, PRODUCTS);
        var planned = TargetReferences.from(plan);
        var current = TargetReferences.from(plan(7, 9, CATEGORY_IDS, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);
        clearInvocations(storage);
        when(categories.findExistingCategoryIds(List.of(42L, 43L, 44L))).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            verify(storage).read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
            verify(storage).read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG);
            // #599 returns the same ID-only fact for a category that might be hidden.
            return Set.of(42L, 44L);
        });

        var facts = facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current);

        assertThat(facts).containsExactly(new CategoryFact(42, EXISTS_VISIBILITY_UNVERIFIED),
            new CategoryFact(43, MISSING), new CategoryFact(44, EXISTS_VISIBILITY_UNVERIFIED));
        assertThat(List.of(planned, current).toString()).doesNotContain("P00000001", "SYN-SHIRT", PRODUCT_TAG, "합성 상품");
        assertThat(plan.products()).extracting(product -> product.categoryId()).containsExactly(44L, 42L, 44L, 43L);
        assertThat(plan).isEqualTo(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        verifyNoMoreInteractions(storage);
    }

    @Test
    void refusesChangedAssociationsEvenWhenCategorySetAndVersionAreUnchanged() {
        var planned = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var swappedCategories = Map.of("SYN-SHIRT", 42L, "SYN-COAT", 44L, "SYN-HAT", 43L);
        var current = TargetReferences.from(plan(7, 8, swappedCategories, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);

        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current),
            MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        verifyNoInteractions(categories);
    }

    @Test
    void refusesMissingCurrentPlanOrChangedCategoryVersion() {
        var planned = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var current = TargetReferences.from(plan(8, 8, CATEGORY_IDS, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);

        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current),
            MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, null),
            MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        verifyNoInteractions(categories);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesAPlanBoundToDifferentSourceContent(boolean plannedMismatch) {
        var matching = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var mismatch = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS.replace("39000", "38000")));
        var previous = facade.read(JOB_ID, OWNER, READ);

        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous,
            plannedMismatch ? mismatch : matching, plannedMismatch ? matching : mismatch), MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        verifyNoInteractions(categories);
    }

    @Test
    void refusesRevokedReadPermissionAndWrongEvidenceScopeBeforeReadingAnything() {
        var planned = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var current = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);
        clearInvocations(jobs, attachments, storage);

        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, Set.of(CATALOG_READ), previous, planned, current),
            MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER + 1, READ, previous, planned, current),
            MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(jobs, attachments, storage, categories);
    }

    @Test
    void refusesChangedSourceAndExpiredResultBeforeCategoryLookup() {
        var planned = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var current = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);
        when(storage.read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG)).thenReturn(bytes(PRODUCTS.replace("39000", "38000")));

        assertMigrationError(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current),
            MigrationErrorCode.IMPORT_PLAN_STALE);

        when(clock.instant()).thenReturn(EXPIRES);
        assertThatThrownBy(() -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current))
            .isInstanceOfSatisfying(JobException.class, error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
        verifyNoInteractions(categories);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refusesEvidenceThatExpiresOrChangesDuringCategoryLookup(boolean expires) {
        var planned = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var current = TargetReferences.from(plan(7, 8, CATEGORY_IDS, PRODUCTS));
        var previous = facade.read(JOB_ID, OWNER, READ);
        clearInvocations(storage);
        when(categories.findExistingCategoryIds(List.of(42L, 43L, 44L))).thenAnswer(invocation -> {
            if (expires) {
                when(clock.instant()).thenReturn(EXPIRES);
            } else {
                when(attachments.findByJobIdAndAttempt(JOB_ID, 2)).thenReturn(Optional.of(result(4)));
            }
            return Set.of(42L);
        });

        Runnable inspect = () -> facade.inspectTargetCategories(JOB_ID, OWNER, READ, previous, planned, current);
        if (expires) {
            assertThatThrownBy(inspect::run).isInstanceOfSatisfying(JobException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
        } else {
            assertMigrationError(inspect, MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        verify(storage).read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
        verify(storage).read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG);
        verifyNoMoreInteractions(storage);
    }

    private static JobResultFile result(long version) {
        return new JobResultFile(140, JOB_ID, 2, "synthetic-worker", "private/synthetic-result", "synthetic.json", "application/json",
            51, "\"synthetic-result-tag\"", true, JobResultFile.State.AVAILABLE, EXPIRES, EXPIRES, EXPIRES, 0, null, version);
    }

    private Plan plan(long categoryVersion, long imageVersion, Map<String, Long> categoryIds, String products) {
        var mappings = new Mappings(categoryVersion, imageVersion, PRODUCT_CODES, categoryIds, NO_PRODUCT_IMAGES);
        var approval = new Approval(planner.sourceRevision(source, bytes(products), bytes(SKUS)), mappings);
        return planner.assemble(approval, source, bytes(products), bytes(SKUS), mappings);
    }

    private static UUID sourceId(int hoursAgo) {
        long millis = NOW.minusSeconds(hoursAgo * 3600L).toEpochMilli();
        return new UUID((millis << 16) | 0x7000L, Long.MIN_VALUE | 1L);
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
}
