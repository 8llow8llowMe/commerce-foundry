package com.commercefoundry.domainlayer.migration;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper;
import com.commercefoundry.domainlayer.migration.domain.model.OptionPricing;
import com.commercefoundry.domainlayer.migration.domain.model.SourceProductRecord;
import com.commercefoundry.domainlayer.migration.domain.model.SourceRow;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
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
        productCode,skuCode,색상,크기,priceDelta
        P00000001,SYN-01,파랑,소형,0
        P00000001,SYN-02,파랑,대형,-2000
        P00000001,SYN-03,빨강,대형,3000
        """;
    private static final List<String> SKU_HEADERS = List.of("productCode", "skuCode", "색상", "크기", "priceDelta");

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

        var productsByKey = new HashMap<String, SourceProductRecord>();
        for (SourceProductRecord product : products) {
            assertThat(productsByKey.putIfAbsent(product.sourceKey(), product)).isNull();
        }
        List<SourceRow> skus = read(SKUS, charset, SKU_HEADERS);
        assertThat(skus).extracting(row -> row.cell("productCode")).containsOnly("P00000001");
        assertThat(skus).extracting(row -> row.cell("skuCode")).doesNotHaveDuplicates();

        SourceProductRecord product = productsByKey.get("P00000001");
        List<Long> originalSkuPrices = skus.stream()
            .map(row -> Math.addExact(productsByKey.get(row.cell("productCode")).salePrice(), Long.parseLong(row.cell("priceDelta"))))
            .toList();
        OptionPricing pricing = OptionPricing.of(originalSkuPrices, product.listPrice());
        assertThat(pricing.basePrice()).isEqualTo(37_000);
        assertThat(pricing.listPrice()).isEqualTo(45_000);
        assertThat(pricing.additionalPrices()).containsExactly(2_000L, 0L, 5_000L);

        List<SkuSnapshot> snapshots = new ArrayList<>();
        for (int index = 0; index < skus.size(); index++) {
            SourceRow row = skus.get(index);
            snapshots.add(new SkuSnapshot(
                row.cell("productCode"),
                row.cell("skuCode"),
                List.of(row.cell("색상"), row.cell("크기")),
                Math.addExact(pricing.basePrice(), pricing.additionalPrices().get(index))
            ));
        }
        assertThat(snapshots).containsExactlyInAnyOrder(
            new SkuSnapshot("P00000001", "SYN-01", List.of("파랑", "소형"), 39_000),
            new SkuSnapshot("P00000001", "SYN-02", List.of("파랑", "대형"), 37_000),
            new SkuSnapshot("P00000001", "SYN-03", List.of("빨강", "대형"), 42_000)
        );
    }

    private List<SourceRow> read(String csv, Charset charset, List<String> requiredHeaders) {
        return reader.read(new ByteArrayInputStream(csv.getBytes(charset)), charset, requiredHeaders, 1_000);
    }

    private record SkuSnapshot(String productCode, String skuCode, List<String> optionValues, long finalPrice) {
    }
}
