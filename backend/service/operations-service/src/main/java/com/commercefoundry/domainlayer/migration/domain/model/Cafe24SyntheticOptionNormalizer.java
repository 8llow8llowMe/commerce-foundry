package com.commercefoundry.domainlayer.migration.domain.model;

import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_COLUMN_UNDECLARED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_COMBINATION_DUPLICATE;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_COMBINATION_INVALID;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_LIST_PRICE_CONFLICT;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_LIST_PRICE_REMOVED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRICE_INVALID;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_DUPLICATE;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_NOT_FOUND;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_REJECTED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SALE_PRICE_CONFLICT;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_KEY_DUPLICATE;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_KEY_REQUIRED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_MISSING;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_PRODUCT_AMBIGUOUS;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_STATUS_INVALID;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.SOURCE_KEY_REQUIRED;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 가이드 §9의 명시적 합성 품목 행을 해석한다. 상품 저장에 쓰는 내부 ID는 product-service가 발급한다. */
public final class Cafe24SyntheticOptionNormalizer {

    private static final String PRODUCT_CODE = "productCode";
    private static final String SKU_CODE = "skuCode";
    private static final String PRICE_DELTA = "priceDelta";
    private static final String SALE_STATUS = "saleStatus";
    private static final Set<String> FIXED_COLUMNS = Set.of(PRODUCT_CODE, SKU_CODE, PRICE_DELTA, SALE_STATUS);
    private static final Pattern SIGNED_AMOUNT = Pattern.compile("[+-]?[0-9]+");
    private static final Pattern CONTROL_OR_FORMAT = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Cs}\\p{Zl}\\p{Zp}]");

    private final List<String> groupColumns;
    private final List<String> requiredColumns;

    /** 전달 순서가 상품의 옵션 그룹 순서다. 머리글 이름과 그룹 이름은 합성 프로파일에서 동일하다. */
    public Cafe24SyntheticOptionNormalizer(List<String> groupColumns) {
        this.groupColumns = List.copyOf(groupColumns);
        if (groupColumns.size() > 5 || new HashSet<>(groupColumns).size() != groupColumns.size()
            || groupColumns.stream().anyMatch(name -> !validName(name, 30) || !name.equals(name.strip()) || FIXED_COLUMNS.contains(name))) {
            throw new IllegalArgumentException("합성 옵션 그룹 머리글이 올바르지 않습니다.");
        }

        List<String> columns = new ArrayList<>(List.of(PRODUCT_CODE, SKU_CODE));
        columns.addAll(groupColumns);
        columns.add(PRICE_DELTA);
        columns.add(SALE_STATUS);
        requiredColumns = List.copyOf(columns);
    }

    public List<String> requiredColumns() {
        return requiredColumns;
    }

    public Result normalize(List<SourceProductRecord> products, List<SourceRow> rows) {
        return normalizeInputs(products.stream().map(ProductInput::accepted).toList(), rows);
    }

    /** 기본 상품 필드에서 거절된 행도 상품 키의 존재 여부와 중복 검사에 반영한다. */
    public Result normalizeMappedProducts(List<Cafe24ProductRowMapper.Mapped> products, List<SourceRow> rows) {
        return normalizeInputs(products.stream().map(ProductInput::fromMapped).toList(), rows);
    }

    private Result normalizeInputs(List<ProductInput> products, List<SourceRow> rows) {
        List<LocatedIssue> issues = new ArrayList<>();
        Map<String, ProductInput> productsByKey = new LinkedHashMap<>();
        Map<String, List<SourceRow>> rowsByKey = new LinkedHashMap<>();
        Set<String> duplicateProducts = new HashSet<>();

        for (ProductInput product : products) {
            String key = product.sourceKey();
            if (key != null && productsByKey.putIfAbsent(key, product) != null) {
                duplicateProducts.add(key);
                issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "sourceKey", OPTION_PRODUCT_DUPLICATE));
            }
        }
        for (SourceRow row : rows) {
            String key = cell(row, PRODUCT_CODE);
            ProductInput product = productsByKey.get(key);
            if (key.isEmpty()) {
                issues.add(issue(SourceFile.SKU, row.rowNumber(), null, "sourceKey", SOURCE_KEY_REQUIRED));
            } else if (product == null) {
                issues.add(issue(SourceFile.SKU, row.rowNumber(), key, "sourceKey", OPTION_PRODUCT_NOT_FOUND));
            } else if (duplicateProducts.contains(key)) {
                issues.add(issue(SourceFile.SKU, row.rowNumber(), key, "sourceKey", OPTION_SKU_PRODUCT_AMBIGUOUS));
            } else if (product.record() == null) {
                issues.add(issue(SourceFile.SKU, row.rowNumber(), key, "sourceKey", OPTION_PRODUCT_REJECTED));
            } else {
                rowsByKey.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
            }
        }
        List<ProductOptions> normalized = new ArrayList<>();
        for (ProductInput product : productsByKey.values()) {
            if (product.record() != null && !duplicateProducts.contains(product.sourceKey())) {
                ProductOptions options = normalizeProduct(product.record(), rowsByKey.getOrDefault(product.sourceKey(), List.of()), issues);
                if (options != null) {
                    normalized.add(options);
                }
            }
        }
        return new Result(normalized, issues);
    }

    private ProductOptions normalizeProduct(SourceProductRecord product, List<SourceRow> rows, List<LocatedIssue> issues) {
        String key = product.sourceKey();
        if (rows.isEmpty()) {
            issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "skus", OPTION_SKU_MISSING));
            return null;
        }
        if (rows.size() > 100 || (groupColumns.isEmpty() && rows.size() != 1)) {
            issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "skus", OPTION_COMBINATION_INVALID));
            return null;
        }

        int initialIssues = issues.size();
        Set<String> skuKeys = new HashSet<>();
        Set<List<String>> combinations = new HashSet<>();
        List<ParsedSku> parsed = new ArrayList<>();
        for (SourceRow row : rows) {
            ParsedSku sku = parseSku(row, product, skuKeys, combinations, issues);
            if (sku != null) {
                parsed.add(sku);
            }
        }
        if (issues.size() != initialIssues) {
            return null;
        }

        List<OptionGroup> groups = new ArrayList<>();
        for (int index = 0; index < groupColumns.size(); index++) {
            int groupIndex = index;
            List<String> values = parsed.stream().map(sku -> sku.optionValues().get(groupIndex)).distinct().toList();
            if (values.size() > 50) {
                issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "optionGroups", OPTION_COMBINATION_INVALID));
                return null;
            }
            groups.add(new OptionGroup(groupColumns.get(index), values));
        }

        OptionPricing pricing = OptionPricing.of(parsed.stream().map(ParsedSku::finalPrice).toList(), product.listPrice());
        if (parsed.stream().anyMatch(sku -> sku.saleStatus() == SaleStatus.ON_SALE)
            && parsed.stream().noneMatch(sku -> sku.saleStatus() == SaleStatus.ON_SALE && sku.finalPrice() == pricing.basePrice())) {
            issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "salePrice", OPTION_SALE_PRICE_CONFLICT));
        }
        if (pricing.listPrice() != null && pricing.listPrice() == pricing.basePrice()) {
            issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "listPrice", OPTION_LIST_PRICE_CONFLICT));
        }
        if (issues.size() != initialIssues) {
            return null;
        }
        if (product.listPrice() != null && pricing.listPrice() == null) {
            issues.add(issue(SourceFile.PRODUCT, product.rowNumber(), key, "listPrice", OPTION_LIST_PRICE_REMOVED));
        }

        List<Sku> skus = new ArrayList<>();
        for (int index = 0; index < parsed.size(); index++) {
            ParsedSku sku = parsed.get(index);
            skus.add(new Sku(sku.sourceKey(), sku.optionValues(), pricing.additionalPrices().get(index), sku.saleStatus()));
        }
        return new ProductOptions(key, pricing.basePrice(), pricing.listPrice(), groups, skus);
    }

    private ParsedSku parseSku(SourceRow row, SourceProductRecord product, Set<String> skuKeys, Set<List<String>> combinations,
        List<LocatedIssue> issues) {
        String productKey = product.sourceKey();
        if (!requiredColumns.containsAll(row.cells().keySet())) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, "optionColumns", OPTION_COLUMN_UNDECLARED));
            return null;
        }
        int initialIssues = issues.size();
        String skuKey = cell(row, SKU_CODE);
        if (skuKey.isEmpty()) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, "skuKey", OPTION_SKU_KEY_REQUIRED));
        } else if (!skuKeys.add(skuKey)) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, "skuKey", OPTION_SKU_KEY_DUPLICATE));
        }
        List<String> values = groupColumns.stream().map(column -> cell(row, column)).toList();
        if (values.stream().anyMatch(value -> !validName(value, 50))) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, "optionValues", OPTION_COMBINATION_INVALID));
        } else if (!combinations.add(values)) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, "optionValues", OPTION_COMBINATION_DUPLICATE));
        }

        SaleStatus status = switch (cell(row, SALE_STATUS)) {
            case "ON_SALE" -> SaleStatus.ON_SALE;
            case "STOP_SELLING" -> SaleStatus.STOP_SELLING;
            default -> null;
        };
        if (status == null) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, SALE_STATUS, OPTION_STATUS_INVALID));
        }
        Long finalPrice = finalPrice(product.salePrice(), cell(row, PRICE_DELTA));
        if (finalPrice == null || finalPrice < 0) {
            issues.add(issue(SourceFile.SKU, row.rowNumber(), productKey, PRICE_DELTA, OPTION_PRICE_INVALID));
        }
        return issues.size() == initialIssues ? new ParsedSku(skuKey, values, finalPrice, status) : null;
    }

    private static Long finalPrice(long base, String delta) {
        if (!SIGNED_AMOUNT.matcher(delta).matches()) {
            return null;
        }
        try {
            return Math.addExact(base, Long.parseLong(delta));
        } catch (NumberFormatException | ArithmeticException exception) {
            return null;
        }
    }

    private static boolean validName(String value, int maxLength) {
        return !value.isBlank() && value.length() <= maxLength && !CONTROL_OR_FORMAT.matcher(value).find();
    }

    private static String cell(SourceRow row, String column) {
        String value = row.cell(column);
        return value == null ? "" : value.strip();
    }

    private static LocatedIssue issue(SourceFile file, int row, String productKey, String field, MigrationIssueCode code) {
        return new LocatedIssue(file, new MigrationIssue(row, productKey, field, code));
    }

    public enum SourceFile {
        PRODUCT, SKU
    }

    public record LocatedIssue(SourceFile sourceFile, MigrationIssue issue) {
    }

    public enum SaleStatus {
        ON_SALE, STOP_SELLING
    }

    public record Result(List<ProductOptions> products, List<LocatedIssue> locatedIssues) {
        public Result {
            products = List.copyOf(products);
            locatedIssues = List.copyOf(locatedIssues);
        }

        public List<MigrationIssue> issues() {
            return locatedIssues.stream().map(LocatedIssue::issue).toList();
        }
    }

    public record ProductOptions(String sourceKey, long basePrice, Long listPrice, List<OptionGroup> groups, List<Sku> skus) {
        public ProductOptions {
            groups = List.copyOf(groups);
            skus = List.copyOf(skus);
        }

        @Override
        public String toString() {
            return "ProductOptions[groups=" + groups.size() + ", skus=" + skus.size() + "]";
        }
    }

    public record OptionGroup(String name, List<String> values) {
        public OptionGroup {
            values = List.copyOf(values);
        }

        @Override
        public String toString() {
            return "OptionGroup[values=" + values.size() + "]";
        }
    }

    public record Sku(String sourceKey, List<String> optionValues, long additionalPrice, SaleStatus saleStatus) {
        public Sku {
            optionValues = List.copyOf(optionValues);
        }

        @Override
        public String toString() {
            return "Sku[optionValues=" + optionValues.size() + ", saleStatus=" + saleStatus + "]";
        }
    }

    private record ProductInput(int rowNumber, String sourceKey, SourceProductRecord record) {

        private static ProductInput accepted(SourceProductRecord product) {
            return new ProductInput(product.rowNumber(), product.sourceKey(), product);
        }

        private static ProductInput fromMapped(Cafe24ProductRowMapper.Mapped mapped) {
            if (mapped.record() != null) {
                return accepted(mapped.record());
            }
            // 상품 매퍼는 거절된 행의 공통 위치와 정제 키를 각 이슈에 보존한다.
            MigrationIssue issue = mapped.issues().getFirst();
            return new ProductInput(issue.rowNumber(), issue.sourceKey(), null);
        }
    }

    private record ParsedSku(String sourceKey, List<String> optionValues, long finalPrice, SaleStatus saleStatus) {
    }
}
