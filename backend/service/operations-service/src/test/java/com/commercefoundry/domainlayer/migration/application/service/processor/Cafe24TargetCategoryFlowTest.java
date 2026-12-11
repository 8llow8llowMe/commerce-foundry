package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightInputProcessor.MAX_BYTES;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryStatus.EXISTS_VISIBILITY_UNVERIFIED;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryStatus.MISSING;
import static com.commercefoundry.security.principal.AdminPermission.CATALOG_READ;
import static com.commercefoundry.security.principal.AdminPermission.REPORT_READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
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
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Snapshot;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.Evidence;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightSourceEvidenceProcessor.PlanRecheck;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.CategoryFact;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24TargetCategoryProcessor.TargetReferences;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Plan;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.PlannedProduct;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.ProductOptions;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SaleStatus;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.Sku;
import com.commercefoundry.security.principal.AdminPermission;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
        productCode,name,salePrice,listPrice
        P00000001,합성 상품 A,39000,35000
        P00000002,합성 상품 B,20000,
        P00000003,합성 상품 C,20000,
        P00000004,합성 상품 D,20000,
        """;
    private static final String SKUS = """
        productCode,skuCode,색상,크기,priceDelta,saleStatus
        P00000001,0000123,파랑,소,-2000,ON_SALE
        P00000001,SYN-A2,빨강,대,3000,STOP_SELLING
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
    private static final List<Long> TARGET_ID_LIST = List.of(42L, 43L, 44L);
    private static final Set<Long> TARGET_IDS = Set.copyOf(TARGET_ID_LIST);
    private static final Mappings APPROVED_MAPPINGS = new Mappings(7, 8, PRODUCT_CODES, CATEGORY_IDS, NO_PRODUCT_IMAGES);

    private final Clock clock = mock(Clock.class);
    private final JobRepositoryPort jobs = mock(JobRepositoryPort.class);
    private final JobResultFileRepositoryPort attachments = mock(JobResultFileRepositoryPort.class);
    private final Cafe24PreflightSourcePort storage = mock(Cafe24PreflightSourcePort.class);
    private final Cafe24TargetCategoryQueryPort categories = mock(Cafe24TargetCategoryQueryPort.class);
    private final Cafe24PreflightJobPayload source = Cafe24PreflightJobPayload.paired(OWNER, Cafe24PreflightEncoding.UTF_8,
        new Snapshot(PRODUCT_ID, (long) bytes(PRODUCTS).length, PRODUCT_TAG), new Snapshot(SKU_ID, (long) bytes(SKUS).length, SKU_TAG));
    private final Cafe24ProductPreflightProcessor preflight = spy(new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader()));
    private final Cafe24PreflightInputProcessor input = new Cafe24PreflightInputProcessor(storage, clock);
    private final Cafe24ValidatedImportPlanProcessor planner = new Cafe24ValidatedImportPlanProcessor(input, preflight);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final DataSourceTransactionManager transactions = new DataSourceTransactionManager(
        new DriverManagerDataSource("jdbc:h2:mem:cafe24-target-categories", "sa", ""));
    private final Cafe24PreflightSourceEvidenceFacade facade = new Cafe24PreflightSourceEvidenceFacade(new JobContextReadProcessor(jobs),
        new JobResultFileProcessor(jobs, attachments, null, null, clock), new Cafe24PreflightSourceEvidenceProcessor(input, planner, preflight, mapper),
        new Cafe24TargetCategoryProcessor(categories), transactions);

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        when(jobs.findById(JOB_ID)).thenAnswer(invocation -> {
            assertReadSnapshot();
            return Optional.of(job(OWNER, 9));
        });
        when(attachments.findByJobIdAndAttempt(JOB_ID, 2)).thenAnswer(invocation -> {
            assertReadSnapshot();
            return Optional.of(result(3));
        });
        when(storage.read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG)).thenAnswer(invocation -> {
            assertOutsideTransaction();
            return bytes(PRODUCTS);
        });
        when(storage.read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG)).thenAnswer(invocation -> {
            assertOutsideTransaction();
            return bytes(SKUS);
        });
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
                doReturn(Optional.of(result(4))).when(attachments).findByJobIdAndAttempt(JOB_ID, 2);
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

    @Test
    void rebuildsTheApprovedPlanWithOneSourcePassAndOnlyReadInteractions() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var approval = approval();
        var prior = planner.assemble(approval, source, bytes(PRODUCTS), bytes(SKUS), APPROVED_MAPPINGS);
        var independentlyReadMappings = new Mappings(7, 8, PRODUCT_CODES, CATEGORY_IDS, NO_PRODUCT_IMAGES);
        clearInvocations(jobs, attachments, storage, preflight);
        when(categories.findExistingCategoryIds(TARGET_ID_LIST)).thenAnswer(invocation -> {
            assertOutsideTransaction();
            verify(attachments, times(2)).findByJobIdAndAttempt(JOB_ID, 2);
            return TARGET_IDS;
        });

        var rebuilt = facade.recheckPlan(JOB_ID, OWNER, READ, previous, new PlanRecheck(prior, approval, independentlyReadMappings)).plan();

        assertThat(rebuilt).isEqualTo(prior).isNotSameAs(prior);
        assertThat(rebuilt.categoryVersion()).isEqualTo(7);
        assertThat(rebuilt.imageVersion()).isEqualTo(8);
        assertThat(rebuilt.products()).extracting(PlannedProduct::categoryId).containsExactly(44L, 42L, 44L, 43L);
        var first = rebuilt.products().getFirst().options();
        assertThat(first.sourceKey()).isEqualTo("P00000001");
        assertThat(first.basePrice()).isEqualTo(37_000);
        assertThat(first.listPrice()).isNull();
        assertThat(first.skus()).containsExactly(new Sku("0000123", List.of("파랑", "소"), 0, SaleStatus.ON_SALE),
            new Sku("SYN-A2", List.of("빨강", "대"), 5_000, SaleStatus.STOP_SELLING));
        assertThatThrownBy(() -> rebuilt.products().clear()).isInstanceOf(UnsupportedOperationException.class);
        verify(preflight).reconcileImportable(eq(StandardCharsets.UTF_8), any(byte[].class), any(byte[].class));
        verify(storage).read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);
        verify(storage).read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG);
        verify(categories).findExistingCategoryIds(TARGET_ID_LIST);
        verify(jobs, times(6)).findById(JOB_ID);
        verify(attachments, times(3)).findByJobIdAndAttempt(JOB_ID, 2);
        verifyNoMoreInteractions(jobs, attachments, storage, categories);
    }

    @ParameterizedTest
    @EnumSource(TargetMappingChange.class)
    void requiresAPlanAndApprovalForTheCurrentCategoryMapping(TargetMappingChange change) {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var priorApproval = approval();
        var prior = plan(7, 8, CATEGORY_IDS, PRODUCTS);
        when(categories.findExistingCategoryIds(TARGET_ID_LIST)).thenReturn(TARGET_IDS);
        assertThat(facade.recheckPlan(JOB_ID, OWNER, READ, previous, new PlanRecheck(prior, priorApproval, APPROVED_MAPPINGS)).plan())
            .isEqualTo(prior);

        // 상품별 연결만 바꾼 경우에도 전체 대상 ID 목록은 기존과 같다.
        var currentMappings = switch (change) {
            case VERSION -> new Mappings(8, 8, PRODUCT_CODES, CATEGORY_IDS, NO_PRODUCT_IMAGES);
            case ASSIGNMENT -> new Mappings(7, 8,
                Map.of("P00000001", "SYN-COAT", "P00000002", "SYN-SHIRT", "P00000003", "SYN-SHIRT", "P00000004", "SYN-HAT"),
                CATEGORY_IDS, NO_PRODUCT_IMAGES);
        };
        clearInvocations(storage, preflight, categories);
        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, priorApproval, currentMappings)), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(storage, preflight, categories);

        var currentApproval = new Approval(priorApproval.source(), currentMappings);
        var currentPlan = planner.assemble(currentApproval, source, bytes(PRODUCTS), bytes(SKUS), currentMappings);
        var rechecked = facade.recheckPlan(JOB_ID, OWNER, READ, previous, new PlanRecheck(currentPlan, currentApproval, currentMappings)).plan();

        assertThat(rechecked).isEqualTo(currentPlan);
        assertThat(rechecked.source()).isEqualTo(prior.source());
        assertThat(rechecked.imageVersion()).isEqualTo(prior.imageVersion());
        if (change == TargetMappingChange.VERSION) {
            assertThat(rechecked.categoryVersion()).isEqualTo(8);
            assertThat(rechecked.products()).isEqualTo(prior.products());
        } else {
            assertThat(rechecked.categoryVersion()).isEqualTo(prior.categoryVersion());
            assertThat(rechecked.products()).extracting(PlannedProduct::categoryId).containsExactly(42L, 44L, 44L, 43L);
        }
        verify(categories).findExistingCategoryIds(TARGET_ID_LIST);
        verifyNoMoreInteractions(categories);
    }

    @Test
    void checksCategoryExistenceAgainWhenAnApprovedPlanPreviouslyPassed() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        when(categories.findExistingCategoryIds(TARGET_ID_LIST)).thenReturn(TARGET_IDS, Set.of(42L, 44L));
        assertThat(facade.recheckPlan(JOB_ID, OWNER, READ, previous, request).plan()).isEqualTo(request.previousPlan());

        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.TARGET_CATEGORY_MISSING);

        verify(categories, times(2)).findExistingCategoryIds(TARGET_ID_LIST);
        verifyNoMoreInteractions(categories);
    }

    @Test
    void rejectsPriorCategoryChangesEvenWhenTheCurrentApprovalAndCategorySetMatch() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var swappedTargets = Map.of("SYN-SHIRT", 42L, "SYN-COAT", 44L, "SYN-HAT", 43L);
        for (Plan prior : List.of(plan(7, 8, swappedTargets, PRODUCTS), plan(9, 8, CATEGORY_IDS, PRODUCTS),
            plan(7, 8, CATEGORY_IDS, PRODUCTS.replace("39000", "38000")))) {
            assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, approval(), APPROVED_MAPPINGS)),
                MigrationErrorCode.TARGET_CATEGORY_PLAN_MISMATCH);
        }
        verifyNoInteractions(categories);
    }

    @Test
    void rejectsPriorDifferentAmountsSkuKeysOrImageVersionBeforeProductLookup() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var prior = plan(7, 8, CATEGORY_IDS, PRODUCTS);
        var options = prior.products().getFirst().options();
        var changedSkus = new ArrayList<>(options.skus());
        var sku = changedSkus.getFirst();
        changedSkus.set(0, new Sku("123", sku.optionValues(), sku.additionalPrice(), sku.saleStatus()));
        var differentAmount = new ProductOptions(options.sourceKey(), 36_999, options.listPrice(), options.groups(), options.skus());
        var differentSkuKey = new ProductOptions(options.sourceKey(), options.basePrice(), options.listPrice(), options.groups(), changedSkus);
        for (Plan mismatch : List.of(withFirstOptions(prior, differentAmount), withFirstOptions(prior, differentSkuKey),
            plan(7, 9, CATEGORY_IDS, PRODUCTS))) {
            assertMigrationError(() -> recheck(previous, new PlanRecheck(mismatch, approval(), APPROVED_MAPPINGS)),
                MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        verifyNoInteractions(categories);
    }

    @Test
    void blocksTheEntirePlanWhenAnyCategoryIsAbsentAndPropagatesProductUnavailability() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        when(categories.findExistingCategoryIds(TARGET_ID_LIST)).thenReturn(Set.of(42L, 44L));
        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.TARGET_CATEGORY_MISSING);

        doThrow(new MigrationException(MigrationErrorCode.TARGET_CATEGORY_LOOKUP_UNAVAILABLE))
            .when(categories).findExistingCategoryIds(TARGET_ID_LIST);
        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.TARGET_CATEGORY_LOOKUP_UNAVAILABLE);
    }

    @ParameterizedTest
    @EnumSource(SnapshotChange.class)
    void rejectsExpiryOrSnapshotChangesWhileWaitingForProduct(SnapshotChange change) {
        var skuExpiresAt = Instant.ofEpochMilli(SKU_ID.getMostSignificantBits() >>> 16).plus(24, ChronoUnit.HOURS);
        if (change == SnapshotChange.SOURCE_EXPIRES) {
            doReturn(Optional.of(result(3, skuExpiresAt.plusSeconds(60)))).when(attachments).findByJobIdAndAttempt(JOB_ID, 2);
        }
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        when(categories.findExistingCategoryIds(TARGET_ID_LIST)).thenAnswer(invocation -> {
            assertOutsideTransaction();
            switch (change) {
                case RESULT_EXPIRES -> when(clock.instant()).thenReturn(EXPIRES);
                case SOURCE_EXPIRES -> when(clock.instant()).thenReturn(skuExpiresAt);
                case JOB -> doReturn(Optional.of(job(OWNER, 10))).when(jobs).findById(JOB_ID);
                case RESULT -> doReturn(Optional.of(result(4))).when(attachments).findByJobIdAndAttempt(JOB_ID, 2);
            }
            return TARGET_IDS;
        });

        switch (change) {
            case RESULT_EXPIRES -> assertThatThrownBy(() -> recheck(previous, request)).isInstanceOfSatisfying(JobException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(JobErrorCode.RESULT_FILE_EXPIRED));
            case SOURCE_EXPIRES -> assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.SOURCE_EXPIRED);
            case JOB, RESULT -> assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        verify(categories).findExistingCategoryIds(TARGET_ID_LIST);
    }

    @Test
    void rejectsASnapshotChangeDuringSourceIoBeforeLookingUpCategories() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        doAnswer(invocation -> {
            assertOutsideTransaction();
            doReturn(Optional.of(result(4))).when(attachments).findByJobIdAndAttempt(JOB_ID, 2);
            return bytes(SKUS);
        }).when(storage).read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG);

        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(categories);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsChangedSourceBytesWithTheSameEtagAndSize(boolean product) {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        if (product) {
            when(storage.read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG)).thenReturn(bytes(PRODUCTS.replace("39000", "38000")));
        } else {
            when(storage.read(OWNER, SKU_ID, MAX_BYTES, SKU_TAG)).thenReturn(bytes(SKUS.replace("0000123", "0000124")));
        }

        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(categories);
    }

    @Test
    void propagatesSourceUnavailabilityBeforeProductLookup() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        doThrow(new MigrationException(MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE))
            .when(storage).read(OWNER, PRODUCT_ID, MAX_BYTES, PRODUCT_TAG);

        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE);
        verifyNoInteractions(categories);
    }

    @Test
    void rejectsMissingApprovalOrMissingOrChangedCurrentMappingsBeforeSourceIo() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var approval = approval();
        var prior = plan(7, 8, CATEGORY_IDS, PRODUCTS);
        clearInvocations(storage);

        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, null, APPROVED_MAPPINGS)),
            MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, new Approval(approval.source(), null), APPROVED_MAPPINGS)),
            MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
        var changedTargetIds = new Mappings(7, 8, PRODUCT_CODES, Map.of("SYN-SHIRT", 99L, "SYN-COAT", 42L, "SYN-HAT", 43L), NO_PRODUCT_IMAGES);
        var changedImageVersion = new Mappings(7, 9, PRODUCT_CODES, CATEGORY_IDS, NO_PRODUCT_IMAGES);
        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, approval, null)), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, approval, changedTargetIds)), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, approval, changedImageVersion)), MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(storage, categories);
    }

    @Test
    void rejectsAnApprovalThatDisagreesWithUnchangedSourceEvidence() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var prior = plan(7, 8, CATEGORY_IDS, PRODUCTS);
        var approvalForChangedBytes = new Approval(
            planner.sourceRevision(source, bytes(PRODUCTS), bytes(SKUS.replace("0000123", "0000124"))), APPROVED_MAPPINGS);
        clearInvocations(preflight);

        assertMigrationError(() -> recheck(previous, new PlanRecheck(prior, approvalForChangedBytes, APPROVED_MAPPINGS)),
            MigrationErrorCode.IMPORT_PLAN_STALE);
        verifyNoInteractions(preflight, categories);
    }

    @Test
    void deniesRevokedPermissionWrongOwnerWrongEvidenceAndCallerTransactionEarly() {
        var previous = facade.read(JOB_ID, OWNER, READ);
        var request = recheckRequest();
        clearInvocations(jobs, attachments, storage);

        for (var permissions : List.of(Set.of(CATALOG_READ), Set.of(REPORT_READ))) {
            assertMigrationError(() -> facade.recheckPlan(JOB_ID, OWNER, permissions, previous, request), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        }
        assertMigrationError(() -> facade.recheckPlan(JOB_ID, OWNER + 1, READ, previous, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertMigrationError(() -> recheck(null, request), MigrationErrorCode.IMPORT_PLAN_STALE);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            assertThatThrownBy(() -> recheck(previous, request)).isInstanceOf(IllegalTransactionStateException.class));
        verifyNoInteractions(jobs, attachments, storage, categories);

        doReturn(Optional.of(job(OWNER + 1, 9))).when(jobs).findById(JOB_ID);
        assertMigrationError(() -> recheck(previous, request), MigrationErrorCode.PREFLIGHT_NOT_FOUND);
        verifyNoInteractions(attachments, storage, categories);
    }

    private void recheck(Evidence previous, PlanRecheck request) {
        facade.recheckPlan(JOB_ID, OWNER, READ, previous, request);
    }

    private PlanRecheck recheckRequest() {
        return new PlanRecheck(plan(7, 8, CATEGORY_IDS, PRODUCTS), approval(), APPROVED_MAPPINGS);
    }

    private Approval approval() {
        return new Approval(planner.sourceRevision(source, bytes(PRODUCTS), bytes(SKUS)), APPROVED_MAPPINGS);
    }

    private static Plan withFirstOptions(Plan plan, ProductOptions options) {
        var products = new ArrayList<>(plan.products());
        var first = products.getFirst();
        products.set(0, new PlannedProduct(first.rowNumber(), first.name(), first.weightGrams(), first.hsCode(),
            options, first.categoryId(), first.managedImageKeys()));
        return new Plan(plan.source(), plan.categoryVersion(), plan.imageVersion(), products);
    }

    private Job job(long owner, long version) {
        return new Job(JOB_ID, JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT, JobStatus.SUCCEEDED, 0, mapper.writeValueAsString(source), null,
            owner, NOW, 2, 3, "synthetic-worker", null, NOW, NOW, null, null, false, null, null, null, null, version);
    }

    private static void assertReadSnapshot() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
        assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())
            .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    private static void assertOutsideTransaction() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    private enum TargetMappingChange {
        VERSION, ASSIGNMENT
    }

    private enum SnapshotChange {
        RESULT_EXPIRES, SOURCE_EXPIRES, JOB, RESULT
    }

    private static JobResultFile result(long version) {
        return result(version, EXPIRES);
    }

    private static JobResultFile result(long version, Instant expiresAt) {
        return new JobResultFile(140, JOB_ID, 2, "synthetic-worker", "private/synthetic-result", "synthetic.json", "application/json",
            51, "\"synthetic-result-tag\"", true, JobResultFile.State.AVAILABLE, expiresAt, expiresAt, expiresAt, 0, null, version);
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
