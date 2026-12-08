package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24PreflightSourcePort;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightJobPayload.Snapshot;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Approval;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.ImageMapping;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.Mappings;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ValidatedImportPlanProcessor.SourceRevision;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24PreflightEncoding;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SaleStatus;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.Sku;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24ValidatedImportPlanProcessorTest {

    private static final Instant NOW = Instant.parse("2026-12-08T02:00:00Z");
    private static final String PRODUCT_CSV = """
        productCode,name,salePrice,listPrice,categoryCode,categoryId
        P00000001,합성 상품 A,39000,35000,UNAPPROVED-COLUMN,999
        P00000002,합성 상품 B,20000,,UNAPPROVED-COLUMN,999
        """;
    private static final String SKU_CSV = """
        productCode,skuCode,색상,크기,priceDelta,saleStatus
        P00000002,SYN-B,검정,소,0,ON_SALE
        P00000001,SYN-A1,파랑,소,-2000,ON_SALE
        P00000001,SYN-A2,빨강,대,3000,STOP_SELLING
        """;
    private static final String IMAGE_REFERENCE = "https://source.example.test/chart.png";
    private static final String IMAGE_KEY = "products/migrated/" + "a".repeat(64) + ".png";
    private static final ImageMapping NO_IMAGES = new ImageMapping(Set.of(), Map.of());
    private static final ImageMapping APPROVED_IMAGE = new ImageMapping(Set.of(IMAGE_REFERENCE), Map.of(IMAGE_REFERENCE, IMAGE_KEY));
    private static final Mappings MAPPINGS = new Mappings(7, 8,
        Map.of("P00000002", "SYN-COAT", "P00000001", "SYN-SHIRT"),
        Map.of("SYN-COAT", 402L, "SYN-SHIRT", 401L),
        Map.of("P00000002", NO_IMAGES, "P00000001", APPROVED_IMAGE));

    private final Cafe24PreflightSourcePort storage = mock(Cafe24PreflightSourcePort.class);
    private final Cafe24ValidatedImportPlanProcessor planner = new Cafe24ValidatedImportPlanProcessor(
        new Cafe24PreflightInputProcessor(storage, Clock.fixed(NOW, ZoneOffset.UTC)),
        new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader()));

    @Test
    void buildsTheSamePlanFromTheApprovedReconciliationInProductOrder() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);

        var plan = planner.assemble(approval, snapshot, bytes(PRODUCT_CSV), bytes(SKU_CSV), MAPPINGS);

        assertThat(plan.source()).isEqualTo(approval.source());
        assertThat(plan.categoryVersion()).isEqualTo(7);
        assertThat(plan.imageVersion()).isEqualTo(8);
        assertThat(plan.products()).hasSize(2);
        var first = plan.products().getFirst();
        assertThat(first.options().sourceKey()).isEqualTo("P00000001");
        assertThat(first.name()).isEqualTo("합성 상품 A");
        assertThat(first.rowNumber()).isOne();
        assertThat(first.options().basePrice()).isEqualTo(37_000);
        assertThat(first.options().listPrice()).isNull();
        assertThat(first.options().groups().getFirst().values()).containsExactly("파랑", "빨강");
        assertThat(first.options().skus()).containsExactly(
            new Sku("SYN-A1", List.of("파랑", "소"), 0, SaleStatus.ON_SALE),
            new Sku("SYN-A2", List.of("빨강", "대"), 5_000, SaleStatus.STOP_SELLING));
        assertThat(first.categoryId()).isEqualTo(401);
        assertThat(first.managedImageKeys()).containsExactlyEntriesOf(Map.of(IMAGE_REFERENCE, IMAGE_KEY));
        var second = plan.products().getLast();
        assertThat(second.options().sourceKey()).isEqualTo("P00000002");
        assertThat(second.options().skus()).extracting(Sku::sourceKey).containsExactly("SYN-B");
        assertThat(second.categoryId()).isEqualTo(402);
        assertThat(second.managedImageKeys()).isEmpty();
        assertThat(planner.assemble(approval, snapshot, bytes(PRODUCT_CSV), bytes(SKU_CSV), MAPPINGS)).isEqualTo(plan);
        assertThat(List.of(plan, first, approval).toString())
            .doesNotContain("P00000001", "합성 상품", "SYN-SHIRT", IMAGE_KEY, IMAGE_REFERENCE, "synthetic-product-etag");
        verifyNoInteractions(storage);
    }

    @Test
    void rejectsMissingApprovalBeforeReadingOrValidatingAnyInput() {
        assertFailure(null, null, null, null, null, MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
    }

    @Test
    void rejectsIncompleteApprovalWithAStableError() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var revision = planner.sourceRevision(snapshot, bytes(PRODUCT_CSV), bytes(SKU_CSV));
        var missingPayload = new Approval(new SourceRevision(null, revision.productSha256(), revision.skuSha256()), MAPPINGS);
        var invalidHash = new Approval(new SourceRevision(snapshot, "synthetic-invalid-hash", revision.skuSha256()), MAPPINGS);

        assertFailure(missingPayload, snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
        assertFailure(invalidHash, snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsChangedFileMetadataEvenWhenTheManifestSchemaAndBodiesMatch(boolean product) {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);
        var changed = product ? snapshot.product() : snapshot.sku();
        var changedTag = new Snapshot(changed.sourceId(), changed.contentLength(), "\"new-synthetic-etag\"");
        var current = Cafe24PreflightJobPayload.paired(snapshot.memberId(), snapshot.encoding(),
            product ? changedTag : snapshot.product(), product ? snapshot.sku() : changedTag);

        assertFailure(approval, current, PRODUCT_CSV, SKU_CSV, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @Test
    void rejectsChangedManifestRolesOrEncoding() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);
        var swapped = Cafe24PreflightJobPayload.paired(snapshot.memberId(), snapshot.encoding(), snapshot.sku(), snapshot.product());
        var changedEncoding = Cafe24PreflightJobPayload.paired(snapshot.memberId(), Cafe24PreflightEncoding.MS949, snapshot.product(), snapshot.sku());

        assertFailure(approval, swapped, PRODUCT_CSV, SKU_CSV, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_STALE);
        assertFailure(approval, changedEncoding, PRODUCT_CSV, SKU_CSV, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsChangedFileContentsEvenWithTheSameVersionMetadataAndLength(boolean product) {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);
        String products = product ? PRODUCT_CSV.replace("39000", "38000") : PRODUCT_CSV;
        String skus = product ? SKU_CSV : SKU_CSV.replace("SYN-A1", "SYN-Z1");

        assertFailure(approval, snapshot, products, skus, MAPPINGS, MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsIndependentlyChangedMappingVersions(boolean category) {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);
        var current = new Mappings(category ? 20 : 7, category ? 8 : 20,
            MAPPINGS.productCategoryCodes(), MAPPINGS.categoryIds(), MAPPINGS.productImages());

        assertFailure(approval, snapshot, PRODUCT_CSV, SKU_CSV, current, MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @Test
    void rejectsSubstitutedMappingsEvenWhenTheirVersionLabelsMatch() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, MAPPINGS);

        assertFailure(approval, snapshot, PRODUCT_CSV, SKU_CSV, new Mappings(7, 8, MAPPINGS.productCategoryCodes(),
            Map.of("SYN-SHIRT", 777L, "SYN-COAT", 402L), MAPPINGS.productImages()), MigrationErrorCode.IMPORT_PLAN_STALE);
        assertFailure(approval, snapshot, PRODUCT_CSV, SKU_CSV, withImageMapping(
            new ImageMapping(Set.of(IMAGE_REFERENCE), Map.of(IMAGE_REFERENCE, "products/migrated/" + "b".repeat(64) + ".png"))),
            MigrationErrorCode.IMPORT_PLAN_STALE);
    }

    @Test
    void rejectsCategoryCoverageThatDoesNotMatchTheExactProductKeys() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var wrongCase = new Mappings(7, 8, Map.of("p00000001", "SYN-SHIRT", "P00000002", "SYN-COAT"),
            MAPPINGS.categoryIds(), MAPPINGS.productImages());
        var noCategory = new Mappings(7, 8, MAPPINGS.productCategoryCodes(),
            Map.of("SYN-COAT", 402L), MAPPINGS.productImages());

        for (Mappings mappings : List.of(wrongCase, noCategory)) {
            assertFailure(approval(snapshot, PRODUCT_CSV, SKU_CSV, mappings), snapshot, PRODUCT_CSV, SKU_CSV, mappings,
                MigrationErrorCode.IMPORT_PLAN_MAPPING_INVALID);
        }
    }

    @Test
    void rejectsMissingOrExtraneousImageApprovalsWithoutReturningTheOtherProduct() {
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var missing = withImageMapping(new ImageMapping(Set.of(IMAGE_REFERENCE), Map.of()));
        var extra = withImageMapping(new ImageMapping(Set.of(), Map.of(IMAGE_REFERENCE, IMAGE_KEY)));
        var invalidKey = withImageMapping(new ImageMapping(Set.of(IMAGE_REFERENCE), Map.of(IMAGE_REFERENCE, "images/chart.png")));
        String paddedReference = " " + IMAGE_REFERENCE + " ";
        var invalidReference = withImageMapping(new ImageMapping(Set.of(paddedReference), Map.of(paddedReference, IMAGE_KEY)));
        for (Mappings mappings : List.of(missing, extra, invalidKey, invalidReference)) {
            assertFailure(approval(snapshot, PRODUCT_CSV, SKU_CSV, mappings), snapshot, PRODUCT_CSV, SKU_CSV, mappings,
                MigrationErrorCode.IMPORT_PLAN_MAPPING_INVALID);
        }
    }

    @Test
    void rejectsTheWholePlanWhenAnySourceRowIsRejected() {
        String badProductCsv = PRODUCT_CSV.replace("39000", "invalid-amount");
        var badProduct = payload(badProductCsv, SKU_CSV);
        assertFailure(approval(badProduct, badProductCsv, SKU_CSV, MAPPINGS), badProduct, badProductCsv, SKU_CSV, MAPPINGS,
            MigrationErrorCode.IMPORT_PLAN_REJECTED);

        String badSkuCsv = SKU_CSV.replace("SYN-A2", "SYN-A1");
        var badSku = payload(PRODUCT_CSV, badSkuCsv);
        assertFailure(approval(badSku, PRODUCT_CSV, badSkuCsv, MAPPINGS), badSku, PRODUCT_CSV, badSkuCsv, MAPPINGS,
            MigrationErrorCode.IMPORT_PLAN_REJECTED);
    }

    @Test
    void doesNotExposeChangesToCallerOwnedMappingCollections() {
        var keys = new HashMap<>(Map.of(IMAGE_REFERENCE, IMAGE_KEY));
        var references = new HashSet<>(Set.of(IMAGE_REFERENCE));
        var images = new HashMap<>(Map.of("P00000001", new ImageMapping(references, keys), "P00000002", NO_IMAGES));
        var mappings = new Mappings(7, 8, MAPPINGS.productCategoryCodes(), MAPPINGS.categoryIds(), images);
        var snapshot = payload(PRODUCT_CSV, SKU_CSV);
        var approval = approval(snapshot, PRODUCT_CSV, SKU_CSV, mappings);
        keys.clear();
        references.clear();
        images.clear();

        var plan = planner.assemble(approval, snapshot, bytes(PRODUCT_CSV), bytes(SKU_CSV), MAPPINGS);
        assertThat(plan.products().getFirst().managedImageKeys()).containsExactlyEntriesOf(Map.of(IMAGE_REFERENCE, IMAGE_KEY));
        assertThatThrownBy(() -> plan.products().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> plan.products().getFirst().managedImageKeys().clear()).isInstanceOf(UnsupportedOperationException.class);
        verifyNoInteractions(storage);
    }

    private void assertFailure(Approval approval, Cafe24PreflightJobPayload current, String productCsv, String skuCsv, Mappings mappings,
                               MigrationErrorCode expected) {
        assertThatThrownBy(() -> planner.assemble(approval, current,
            productCsv == null ? null : bytes(productCsv), skuCsv == null ? null : bytes(skuCsv), mappings))
            .isInstanceOfSatisfying(MigrationException.class, error -> {
                assertThat(error.getErrorCode()).isEqualTo(expected);
                assertThat(error.getMessage()).isEqualTo(expected.getMessage());
                assertThat(error.getCause()).isNull();
            });
        verifyNoInteractions(storage);
    }

    private Approval approval(Cafe24PreflightJobPayload snapshot, String products, String skus, Mappings mappings) {
        return new Approval(planner.sourceRevision(snapshot, bytes(products), bytes(skus)), mappings);
    }

    private static Mappings withImageMapping(ImageMapping first) {
        return new Mappings(7, 8, MAPPINGS.productCategoryCodes(), MAPPINGS.categoryIds(),
            Map.of("P00000001", first, "P00000002", NO_IMAGES));
    }

    private static Cafe24PreflightJobPayload payload(String products, String skus) {
        return Cafe24PreflightJobPayload.paired(12, Cafe24PreflightEncoding.UTF_8,
            new Snapshot(sourceId(1), (long) bytes(products).length, "\"synthetic-product-etag\""),
            new Snapshot(sourceId(2), (long) bytes(skus).length, "\"synthetic-sku-etag\""));
    }

    private static UUID sourceId(int hoursAgo) {
        long time = NOW.minus(hoursAgo, ChronoUnit.HOURS).toEpochMilli();
        return new UUID((time << 16) | 0x7000L, Long.MIN_VALUE | 1L);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
