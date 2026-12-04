package com.commercefoundry.domainlayer.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.OptionGroup;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SaleStatus;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.Sku;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssue;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import com.commercefoundry.domainlayer.migration.domain.model.SourceProductRecord;
import com.commercefoundry.domainlayer.migration.domain.model.SourceRow;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24SyntheticReconciliationTest {

    private static final Cafe24ProductColumns COLUMNS =
        new Cafe24ProductColumns("productCode", "name", "salePrice", "listPrice", "weight", WeightUnit.GRAM, "hsCode");
    private static final String PRODUCTS = """
        productCode,name,salePrice,listPrice,weight,hsCode
        P00000001," 합성 상품, 하나 ","39,000원",45000,250.5,0123.45
        P00000002,합성 상품 둘,1000
        """;
    // 테스트용 품목 열이다. 실제 카페24 옵션 헤더나 데이터 구조를 가정하지 않는다.
    private static final String SKUS = """
        productCode,skuCode,색상,크기,priceDelta,saleStatus
        P00000001,SYN-01,파랑,소형,0,STOP_SELLING
        P00000001,SYN-02,파랑,대형,-2000,ON_SALE
        P00000001,SYN-03,빨강,대형,+3000,ON_SALE
        """;
    private static final Cafe24SyntheticOptionNormalizer OPTIONS = new Cafe24SyntheticOptionNormalizer(List.of("색상", "크기"));
    private static final Cafe24SyntheticOptionNormalizer NO_OPTIONS = new Cafe24SyntheticOptionNormalizer(List.of());
    private static final String SKU_HEADER = "productCode,skuCode,색상,크기,priceDelta,saleStatus\n";

    private final CsvMigrationSourceReader reader = new CsvMigrationSourceReader();
    private final Cafe24ProductRowMapper mapper = new Cafe24ProductRowMapper(COLUMNS);

    @ParameterizedTest
    @ValueSource(strings = {"UTF-8", "MS949"})
    @DisplayName("합성 상품의 기본 필드와 품목 키·조합·최종가를 실제 CSV 읽기 경로에서 대조한다")
    void reconcilesSyntheticProductsAndSkus(String charsetName) {
        Charset charset = Charset.forName(charsetName);
        List<SourceProductRecord> products = read(PRODUCTS, charset, List.of("productCode", "name", "salePrice")).stream()
            .map(mapper::map)
            .map(mapped -> {
                assertThat(mapped.issues()).isEmpty();
                return mapped.record();
            })
            .toList();
        assertThat(products).containsExactly(
            new SourceProductRecord(1, "P00000001", "합성 상품, 하나", 39_000, 45_000L, 251, "012345"),
            new SourceProductRecord(2, "P00000002", "합성 상품 둘", 1_000, null, null, null)
        );

        var result = OPTIONS.normalize(products.subList(0, 1), read(SKUS, charset, OPTIONS.requiredColumns()));
        assertThat(result.issues()).isEmpty();
        assertThat(result.products()).singleElement().satisfies(product -> {
            assertThat(product.sourceKey()).isEqualTo("P00000001");
            assertThat(product.basePrice()).isEqualTo(37_000);
            assertThat(product.listPrice()).isEqualTo(45_000L);
            assertThat(product.groups()).containsExactly(new OptionGroup("색상", List.of("파랑", "빨강")),
                new OptionGroup("크기", List.of("소형", "대형")));
            assertThat(product.skus()).containsExactly(
                new Sku("SYN-01", List.of("파랑", "소형"), 2_000, SaleStatus.STOP_SELLING),
                new Sku("SYN-02", List.of("파랑", "대형"), 0, SaleStatus.ON_SALE),
                new Sku("SYN-03", List.of("빨강", "대형"), 5_000, SaleStatus.ON_SALE));
            assertThat(product.skus()).extracting(sku -> Math.addExact(product.basePrice(), sku.additionalPrice()))
                .containsExactly(39_000L, 37_000L, 42_000L);
        });

        String single = "productCode,skuCode,priceDelta,saleStatus\nP00000002,SYN-01,0,STOP_SELLING\n";
        var noOptions = NO_OPTIONS.normalize(products.subList(1, 2), read(single, charset, NO_OPTIONS.requiredColumns()));
        assertThat(noOptions.issues()).isEmpty();
        assertThat(noOptions.products()).singleElement().satisfies(product -> {
            assertThat(product.basePrice()).isEqualTo(1_000);
            assertThat(product.groups()).isEmpty();
            assertThat(product.skus()).containsExactly(new Sku("SYN-01", List.of(), 0, SaleStatus.STOP_SELLING));
        });
    }

    @Test
    void rejectsDuplicateKeysAndCombinationsWithoutReturningPartialProduct() {
        var result = normalize(List.of(product(1, "P00000001", null), product(2, "P00000002", null)), """
            P00000001,SYN-01,파랑,소형,0,ON_SALE
            P00000001, SYN-01 ,파랑,소형,0,ON_SALE
            P00000003,SYN-03,빨강,대형,0,ON_SALE
            ,SYN-04,빨강,대형,0,ON_SALE
            """);

        assertThat(result.products()).isEmpty();
        assertThat(result.issues()).containsExactlyInAnyOrder(
            new MigrationIssue(2, "P00000001", "skuKey", MigrationIssueCode.OPTION_SKU_KEY_DUPLICATE),
            new MigrationIssue(2, "P00000001", "optionValues", MigrationIssueCode.OPTION_COMBINATION_DUPLICATE),
            new MigrationIssue(3, "P00000003", "sourceKey", MigrationIssueCode.OPTION_PRODUCT_NOT_FOUND),
            new MigrationIssue(4, null, "sourceKey", MigrationIssueCode.SOURCE_KEY_REQUIRED),
            new MigrationIssue(2, "P00000002", "skus", MigrationIssueCode.OPTION_SKU_MISSING));
    }

    @Test
    void rejectsDuplicateProductsAndMissingNamesStatesOrUnrepresentablePrices() {
        var result = normalize(List.of(product(1, "P00000001", null), product(2, "P00000001", null), product(3, "P00000002", null)), """
            P00000002,,파랑,,-1001,SOLD_OUT
            P00000002,SYN-02,빨강,대형,9223372036854775807,ON_SALE
            P00000002,SYN-03,파랑,대형,,ON_SALE
            """);

        assertThat(result.products()).isEmpty();
        assertThat(result.issues()).containsExactlyInAnyOrder(
            new MigrationIssue(2, "P00000001", "sourceKey", MigrationIssueCode.OPTION_PRODUCT_DUPLICATE),
            new MigrationIssue(1, "P00000002", "skuKey", MigrationIssueCode.OPTION_SKU_KEY_REQUIRED),
            new MigrationIssue(1, "P00000002", "optionValues", MigrationIssueCode.OPTION_COMBINATION_INVALID),
            new MigrationIssue(1, "P00000002", "saleStatus", MigrationIssueCode.OPTION_STATUS_INVALID),
            new MigrationIssue(1, "P00000002", "priceDelta", MigrationIssueCode.OPTION_PRICE_INVALID),
            new MigrationIssue(2, "P00000002", "priceDelta", MigrationIssueCode.OPTION_PRICE_INVALID),
            new MigrationIssue(3, "P00000002", "priceDelta", MigrationIssueCode.OPTION_PRICE_INVALID));
        assertThat(result.issues().toString()).doesNotContain("SYN-02", "빨강", "9223372036854775807", "SOLD_OUT");
    }

    @Test
    void preservesStatusesOrHoldsTheProductWithAnIncompatiblePrice() {
        var result = normalize(List.of(product(1, "P00000001", 900L), product(2, "P00000002", null),
            product(3, "P00000003", 800L), product(4, "P00000004", null)), """
            P00000001,SYN-01,파랑,소형,-100,ON_SALE
            P00000002,SYN-01,파랑,소형,-100,STOP_SELLING
            P00000002,SYN-02,파랑,대형,0,ON_SALE
            P00000003,SYN-01,파랑,소형,0,STOP_SELLING
            P00000004,SYN-01,파랑,소형,0,STOP_SELLING
            P00000004,SYN-02,파랑,대형,0,ON_SALE
            """);

        assertThat(result.products()).extracting(Cafe24SyntheticOptionNormalizer.ProductOptions::sourceKey)
            .containsExactly("P00000003", "P00000004");
        assertThat(result.products().getFirst().listPrice()).isNull();
        assertThat(result.products().getLast().skus()).extracting(Sku::saleStatus)
            .containsExactly(SaleStatus.STOP_SELLING, SaleStatus.ON_SALE);
        assertThat(result.issues()).containsExactlyInAnyOrder(
            new MigrationIssue(1, "P00000001", "listPrice", MigrationIssueCode.OPTION_LIST_PRICE_CONFLICT),
            new MigrationIssue(2, "P00000002", "salePrice", MigrationIssueCode.OPTION_SALE_PRICE_CONFLICT),
            new MigrationIssue(3, "P00000003", "listPrice", MigrationIssueCode.OPTION_LIST_PRICE_REMOVED));
    }

    @Test
    void rejectsAnUndeclaredGroupInsteadOfLosingItsValue() {
        String csv = "productCode,skuCode,priceDelta,saleStatus,색상\nP00000001,SYN-01,0,ON_SALE,파랑\n";
        var result = NO_OPTIONS.normalize(List.of(product(1, "P00000001", null)),
            read(csv, StandardCharsets.UTF_8, NO_OPTIONS.requiredColumns()));

        assertThat(result.products()).isEmpty();
        assertThat(result.issues()).containsExactly(
            new MigrationIssue(1, "P00000001", "optionColumns", MigrationIssueCode.OPTION_COLUMN_UNDECLARED));
    }

    private Cafe24SyntheticOptionNormalizer.Result normalize(List<SourceProductRecord> products, String rows) {
        return OPTIONS.normalize(products, read(SKU_HEADER + rows, StandardCharsets.UTF_8, OPTIONS.requiredColumns()));
    }

    private static SourceProductRecord product(int row, String key, Long listPrice) {
        return new SourceProductRecord(row, key, "합성 상품", 1_000, listPrice, null, null);
    }

    private List<SourceRow> read(String csv, Charset charset, List<String> requiredHeaders) {
        return reader.read(new ByteArrayInputStream(csv.getBytes(charset)), charset, requiredHeaders, 1_000);
    }

}
