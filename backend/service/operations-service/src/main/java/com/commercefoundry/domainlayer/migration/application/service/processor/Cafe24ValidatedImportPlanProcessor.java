package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24PreflightInputProcessor.MAX_BYTES;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ProductPreflightProcessor.SYNTHETIC_COLUMNS_V1;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ProductPreflightProcessor.SYNTHETIC_MAX_ROWS;
import static com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24ProductPreflightProcessor.SYNTHETIC_OPTION_GROUPS_V1;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper.Mapped;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.ProductOptions;
import com.commercefoundry.domainlayer.migration.domain.model.SourceProductRecord;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 이미 확보한 합성 입력을 대조하는 내부 경계. 승인 기록은 신뢰된 호출자가 제공한다. */
@Component
@RequiredArgsConstructor
class Cafe24ValidatedImportPlanProcessor {

    private static final String SHA256_HEX = "[0-9a-f]{64}";
    private static final Pattern SHA256 = Pattern.compile(SHA256_HEX);
    private static final Pattern D5_KEY = Pattern.compile("products/migrated/" + SHA256_HEX + "\\.(?:jpg|png|webp)");

    private final Cafe24PreflightInputProcessor input;
    private final Cafe24ProductPreflightProcessor preflight;

    SourceRevision sourceRevision(Cafe24PreflightJobPayload snapshot, byte[] productCsv, byte[] skuCsv) {
        if (snapshot == null || snapshot.memberId() < 1 || snapshot.encoding() == null || !snapshot.hasPairedV1()) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        var product = snapshot.product();
        var sku = snapshot.sku();
        input.requireReadable(product);
        input.requireReadable(sku);
        if (productCsv == null || skuCsv == null || productCsv.length != product.contentLength() || skuCsv.length != sku.contentLength()) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        return new SourceRevision(snapshot, sha256(productCsv), sha256(skuCsv));
    }

    Plan assemble(Approval approval, Cafe24PreflightJobPayload currentSource, byte[] productCsv, byte[] skuCsv, Mappings currentMappings) {
        if (approval == null || approval.source() == null || !approval.source().complete() || approval.mappings() == null) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_UNAPPROVED);
        }
        if (!approval.source().payload().equals(currentSource) || !approval.mappings().equals(currentMappings)
            || productCsv == null || skuCsv == null || productCsv.length > MAX_BYTES || skuCsv.length > MAX_BYTES) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        // 해시 대조와 CSV 검사가 동일한 본문을 읽도록 호출자의 배열과 분리한다.
        byte[] products = productCsv.clone();
        byte[] skus = skuCsv.clone();
        SourceRevision source = sourceRevision(currentSource, products, skus);
        if (!approval.source().equals(source)) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_STALE);
        }
        var reconciled = preflight.reconcile(new ByteArrayInputStream(products), new ByteArrayInputStream(skus),
            currentSource.encoding().charset(), SYNTHETIC_COLUMNS_V1, SYNTHETIC_OPTION_GROUPS_V1, SYNTHETIC_MAX_ROWS);
        if (reconciled.products().isEmpty() || reconciled.hasRejection()) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_REJECTED);
        }

        Map<String, SourceProductRecord> byKey = reconciled.products().stream().map(Mapped::record)
            .collect(Collectors.toMap(SourceProductRecord::sourceKey, Function.identity()));
        if (currentMappings.categoryVersion() < 1 || currentMappings.imageVersion() < 1
            || !byKey.keySet().equals(currentMappings.productCategoryCodes().keySet())
            || !byKey.keySet().equals(currentMappings.productImages().keySet())) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_MAPPING_INVALID);
        }
        List<PlannedProduct> plannedProducts = reconciled.options().products().stream()
            .map(options -> plannedProduct(byKey.get(options.sourceKey()), options, currentMappings))
            .toList();
        return new Plan(source, currentMappings.categoryVersion(), currentMappings.imageVersion(), plannedProducts);
    }

    private static PlannedProduct plannedProduct(SourceProductRecord product, ProductOptions options, Mappings mappings) {
        String categoryCode = mappings.productCategoryCodes().get(product.sourceKey());
        Long categoryId = mappings.categoryIds().get(categoryCode);
        ImageMapping images = mappings.productImages().get(product.sourceKey());
        if (categoryCode.isBlank() || categoryId == null || categoryId < 1
            || !images.references().equals(images.managedKeys().keySet())
            || images.references().stream().anyMatch(reference -> reference.isBlank() || !reference.equals(reference.strip()))
            || images.managedKeys().values().stream().anyMatch(key -> !D5_KEY.matcher(key).matches())) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_MAPPING_INVALID);
        }
        return new PlannedProduct(product.rowNumber(), product.name(), product.weightGrams(), product.hsCode(), options, categoryId, images.managedKeys());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    record SourceRevision(Cafe24PreflightJobPayload payload, String productSha256, String skuSha256) {

        private boolean complete() {
            return payload != null && productSha256 != null && skuSha256 != null
                && SHA256.matcher(productSha256).matches() && SHA256.matcher(skuSha256).matches();
        }

        @Override
        public String toString() {
            return "SourceRevision[redacted]";
        }
    }

    record Approval(SourceRevision source, Mappings mappings) {
    }

    record Mappings(long categoryVersion, long imageVersion, Map<String, String> productCategoryCodes,
        Map<String, Long> categoryIds, Map<String, ImageMapping> productImages) {

        Mappings {
            productCategoryCodes = Map.copyOf(productCategoryCodes);
            categoryIds = Map.copyOf(categoryIds);
            productImages = Map.copyOf(productImages);
        }

        @Override
        public String toString() {
            return "Mappings[redacted]";
        }
    }

    record ImageMapping(Set<String> references, Map<String, String> managedKeys) {

        ImageMapping {
            references = Set.copyOf(references);
            managedKeys = Map.copyOf(managedKeys);
        }

        @Override
        public String toString() {
            return "ImageMapping[redacted]";
        }
    }

    record Plan(SourceRevision source, long categoryVersion, long imageVersion, List<PlannedProduct> products) {

        Plan {
            products = List.copyOf(products);
        }

        @Override
        public String toString() {
            return "Plan[productCount=" + products.size() + "]";
        }
    }

    record PlannedProduct(int rowNumber, String name, Integer weightGrams, String hsCode, ProductOptions options,
        long categoryId, Map<String, String> managedImageKeys) {

        PlannedProduct {
            managedImageKeys = Map.copyOf(managedImageKeys);
        }

        @Override
        public String toString() {
            return "PlannedProduct[redacted]";
        }
    }
}
