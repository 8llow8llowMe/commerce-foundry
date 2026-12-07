package com.commercefoundry.domainlayer.migration.application.service.processor;

import static com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SourceFile.PRODUCT;
import static com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SourceFile.SKU;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_DUPLICATE;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_NOT_FOUND;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_PRODUCT_REJECTED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_KEY_DUPLICATE;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_KEY_REQUIRED;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_MISSING;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.OPTION_SKU_PRODUCT_AMBIGUOUS;
import static com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode.SOURCE_KEY_REQUIRED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductOptionPreflightInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductOptionPreflightInfo.OptionIssue;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

class Cafe24ProductOptionPreflightTest {

    private static final Cafe24ProductColumns COLUMNS =
        new Cafe24ProductColumns("productCode", "name", "salePrice", "listPrice", "weight", WeightUnit.GRAM, "hsCode");
    private static final String PRODUCT_HEADER = "productCode,name,salePrice,weight\n";
    private static final String SKU_HEADER = "productCode,skuCode,색상,priceDelta,saleStatus\n";
    private static final String PRODUCT_CSV = PRODUCT_HEADER + "CASE_OK,합성상품 비공개표지,39000,0\n";
    private static final String SKU_CSV = SKU_HEADER + "CASE_OK,CASE_SKU_KEY,비공개 합성색상,0,ON_SALE\n";

    private final Cafe24ProductPreflightProcessor preflight = new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader());

    @Test
    @DisplayName("기본 상품 검증과 옵션 대조를 연결하고 서로 다른 입력의 행과 사유를 구분한다")
    void reconcilesBothFilesWithSanitizedSourceLocations() {
        String products = PRODUCT_CSV + """
            CASE_DUP_SKU,합성상품,39000,
            CASE_MISSING,합성상품,39000,
            CASE_REJECTED,,비공개 합성오류,
            CASE_PRODUCT_DUP,,39000,
             CASE_PRODUCT_DUP ,합성상품,39000,
            ,합성상품,39000,
            CASE_OK_SECOND,합성상품,39000,
            """;
        String skus = SKU_HEADER + """
            CASE_ORPHAN,CASE_ORPHAN_SKU,합성색상,0,ON_SALE
            CASE_REJECTED,CASE_REJECTED_SKU,합성색상,0,ON_SALE
            CASE_DUP_SKU,CASE_DUPLICATE_SKU,합성색상 A,0,ON_SALE
            CASE_DUP_SKU, CASE_DUPLICATE_SKU ,합성색상 B,0,ON_SALE
            CASE_DUP_SKU,,합성색상 C,0,ON_SALE
            CASE_PRODUCT_DUP,CASE_DUP_PRODUCT_SKU,합성색상,0,ON_SALE
            CASE_OK,CASE_SKU_KEY,비공개 합성색상,0,ON_SALE
            CASE_OK_SECOND,CASE_SKU_KEY,다른 합성색상,0,ON_SALE
            ,CASE_NO_PRODUCT_SKU,합성색상,0,ON_SALE
            """;
        Cafe24ProductOptionPreflightInfo report = reconcile(products, skus, 9);

        assertThat(report.products()).isEqualTo(preflight.validate(stream(products), StandardCharsets.UTF_8, COLUMNS, 9));
        assertThat(report.products().inspectedRows()).isEqualTo(8);
        assertThat(report.products().acceptedRows()).isEqualTo(5);
        assertThat(report.products().rejectedRows()).isEqualTo(3);
        assertThat(report.options().inspectedSkuRows()).isEqualTo(9);
        assertThat(report.options().normalizedProducts()).isEqualTo(2);
        assertThat(report.options().normalizedSkus()).isEqualTo(2);
        assertThat(report.options().issueCounts()).isEqualTo(Map.of(
            OPTION_PRODUCT_DUPLICATE, 1, OPTION_PRODUCT_NOT_FOUND, 1, OPTION_PRODUCT_REJECTED, 1,
            SOURCE_KEY_REQUIRED, 1, OPTION_SKU_KEY_DUPLICATE, 1, OPTION_SKU_KEY_REQUIRED, 1, OPTION_SKU_MISSING, 1, OPTION_SKU_PRODUCT_AMBIGUOUS, 1
        ));
        assertThat(report.options().issues()).containsExactly(
            new OptionIssue(PRODUCT, 6, "sourceKey", OPTION_PRODUCT_DUPLICATE),
            new OptionIssue(SKU, 1, "sourceKey", OPTION_PRODUCT_NOT_FOUND),
            new OptionIssue(SKU, 2, "sourceKey", OPTION_PRODUCT_REJECTED),
            new OptionIssue(SKU, 6, "sourceKey", OPTION_SKU_PRODUCT_AMBIGUOUS),
            new OptionIssue(SKU, 9, "sourceKey", SOURCE_KEY_REQUIRED),
            new OptionIssue(SKU, 4, "skuKey", OPTION_SKU_KEY_DUPLICATE),
            new OptionIssue(SKU, 5, "skuKey", OPTION_SKU_KEY_REQUIRED),
            new OptionIssue(PRODUCT, 3, "skus", OPTION_SKU_MISSING)
        );

        var writer = JsonMapper.builder().build().writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        String json = writer.writeValueAsString(report);
        assertThat(json).doesNotContain("CASE_", "비공개", "합성상품", "39000", "sourceKey\":", "optionValues");
        Cafe24ProductOptionPreflightInfo repeated = reconcile(products, skus, 9);
        assertThat(repeated).isEqualTo(report);
        assertThat(writer.writeValueAsString(repeated)).isEqualTo(json);
    }

    @Test
    @DisplayName("상품과 품목 파일 각각의 상한을 적용하고 실패 후 다시 검증한다")
    void rowLimitsDoNotLeavePartialOrStaleResults() {
        assertFileFailure(PRODUCT_CSV + "CASE_SECOND,합성상품,1000,\n", SKU_CSV, 1, MigrationErrorCode.SOURCE_ROW_LIMIT_EXCEEDED);
        assertFileFailure(PRODUCT_CSV, SKU_CSV + "CASE_OK,CASE_SECOND,합성색상,0,ON_SALE\n", 1,
            MigrationErrorCode.SOURCE_ROW_LIMIT_EXCEEDED);

        Cafe24ProductOptionPreflightInfo report = reconcile(PRODUCT_CSV, SKU_CSV, 1);
        assertThat(report.options().normalizedSkus()).isEqualTo(1);
        assertThat(report.options().issues()).isEmpty();
    }

    @Test
    @DisplayName("품목 머리글 누락과 후반 입력 손상은 원본 값 없는 파일 오류로 끝난다")
    void badSkuSourceDoesNotExposeRawSourceOrReturnAPartialReport() {
        assertFileFailure(PRODUCT_CSV, "productCode,skuCode,priceDelta,saleStatus\n", 9, MigrationErrorCode.SOURCE_COLUMN_MISSING);
        assertFileFailure(PRODUCT_CSV, SKU_CSV + "CASE_OK,\"비공개 합성 손상\n", 9, MigrationErrorCode.SOURCE_UNREADABLE);
        byte[] malformed = SKU_CSV.getBytes(StandardCharsets.UTF_8);
        malformed[malformed.length - 2] = (byte) 0xFF;
        assertThatThrownBy(() -> preflight.validateWithOptions(
            stream(PRODUCT_CSV), new ByteArrayInputStream(malformed), StandardCharsets.UTF_8, COLUMNS, List.of("색상"), 9
        )).isInstanceOfSatisfying(MigrationException.class, ex -> {
            assertThat(ex.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_UNREADABLE);
            assertThat(ex).hasNoCause();
        });
    }

    private Cafe24ProductOptionPreflightInfo reconcile(String products, String skus, int limit) {
        return preflight.validateWithOptions(stream(products), stream(skus), StandardCharsets.UTF_8, COLUMNS, List.of("색상"), limit);
    }

    private void assertFileFailure(String products, String skus, int limit, MigrationErrorCode code) {
        assertThatThrownBy(() -> reconcile(products, skus, limit)).isInstanceOfSatisfying(MigrationException.class, exception -> {
            assertThat(exception.getErrorCode()).isEqualTo(code);
            assertThat(exception).hasNoCause();
            assertThat(exception.getMessage()).doesNotContain("CASE_", "비공개");
        });
    }

    private static ByteArrayInputStream stream(String csv) {
        return new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8));
    }
}
