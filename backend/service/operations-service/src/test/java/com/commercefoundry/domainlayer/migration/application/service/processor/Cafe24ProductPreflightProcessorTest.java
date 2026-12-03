package com.commercefoundry.domainlayer.migration.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;

import com.commercefoundry.domainlayer.migration.adapter.out.file.CsvMigrationSourceReader;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo.RowIssue;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Cafe24ProductPreflightProcessorTest {

    private static final Cafe24ProductColumns COLUMNS =
        new Cafe24ProductColumns("code", "name", "price", "listPrice", "weight", WeightUnit.KILOGRAM, "hs");

    private final Cafe24ProductPreflightProcessor processor = new Cafe24ProductPreflightProcessor(new CsvMigrationSourceReader());

    @Test
    @DisplayName("모든 행과 칸을 검증하며 경고만 있는 행은 통과하고 거절 행 뒤의 정상 행도 센다")
    void validatesAllRowsAndAggregatesIssuesInInputOrder() {
        String csv = Character.toString(0xFEFF) + """
            code,name,price,listPrice,weight,hs,description
            P00000001,"첫 합성 상품, 1","39,000",50000,0.25,6211.43,"첫 합성 문장
            둘째 합성 문장"

            P00000002,합성 경고 상품,1000,,0,HS-MARKER,
            P00000003,,판매가 오류,정가 오류,,HS-MARKER,
            ,합성 상품 4,1000,,,,
            P00000005,마지막 합성 상품,1000,,,,
            """;

        Cafe24ProductPreflightInfo report = validate(csv, StandardCharsets.UTF_8, COLUMNS);

        assertThat(report.inspectedRows()).isEqualTo(5);
        assertThat(report.acceptedRows()).isEqualTo(3);
        assertThat(report.rejectedRows()).isEqualTo(2);
        assertThat(report.issueCounts()).containsOnly(
            entry(MigrationIssueCode.WEIGHT_INVALID, 1),
            entry(MigrationIssueCode.HS_CODE_INVALID, 2),
            entry(MigrationIssueCode.NAME_REQUIRED, 1),
            entry(MigrationIssueCode.PRICE_INVALID, 2),
            entry(MigrationIssueCode.SOURCE_KEY_REQUIRED, 1)
        );
        assertThat(report.issues()).extracting(RowIssue::rowNumber, RowIssue::field, RowIssue::code).containsExactly(
            tuple(2, "weightGrams", MigrationIssueCode.WEIGHT_INVALID),
            tuple(2, "hsCode", MigrationIssueCode.HS_CODE_INVALID),
            tuple(3, "name", MigrationIssueCode.NAME_REQUIRED),
            tuple(3, "salePrice", MigrationIssueCode.PRICE_INVALID),
            tuple(3, "listPrice", MigrationIssueCode.PRICE_INVALID),
            tuple(3, "hsCode", MigrationIssueCode.HS_CODE_INVALID),
            tuple(4, "sourceKey", MigrationIssueCode.SOURCE_KEY_REQUIRED)
        );
        assertThat(report.toString()).doesNotContain("P00000002", "P00000003", "합성 상품", "HS-MARKER", "판매가 오류", "정가 오류", "39000");
        assertThatThrownBy(() -> report.issues().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> report.issueCounts().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("설정한 컬럼명과 인코딩을 사용하고 선택 열은 없어도 통과한다")
    void usesConfiguredHeadersAndCharset() {
        Cafe24ProductColumns columns =
            new Cafe24ProductColumns("합성코드", "합성이름", "합성가격", "합성정가", "합성무게", WeightUnit.GRAM, "합성HS");
        String csv = """
            합성코드,합성이름,합성가격
            P00000001,합성 상품,1000
            """;

        Cafe24ProductPreflightInfo report = validate(csv, Charset.forName("MS949"), columns);

        assertThat(report).isEqualTo(new Cafe24ProductPreflightInfo(1, 1, 0, Map.of(), List.of()));
    }

    @Test
    @DisplayName("필수 머리글만 있는 파일은 검증한 행이 없다")
    void headerOnlyHasZeroRows() {
        String csv = """
            code,name,price
            """;

        assertThat(validate(csv, StandardCharsets.UTF_8, COLUMNS))
            .isEqualTo(new Cafe24ProductPreflightInfo(0, 0, 0, Map.of(), List.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "name,price\n", "code,price\n", "code,name\n"})
    @DisplayName("빈 파일 또는 필수 머리글 누락은 기존 파일 오류로 전달한다")
    void missingRequiredHeader(String csv) {
        assertThatThrownBy(() -> validate(csv, StandardCharsets.UTF_8, COLUMNS))
            .isInstanceOfSatisfying(MigrationException.class, exception ->
                assertThat(exception.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_COLUMN_MISSING)
            );
    }

    @Test
    @DisplayName("뒤쪽 행의 CSV 형식이 깨졌으면 기존 파일 오류를 전달하고 일부 보고서는 반환하지 않는다")
    void laterMalformedRecordFailsTheFile() {
        String csv = """
            code,name,price
            P00000001,정상 합성 상품,1000
            P00000002,"합성 오류 셀
            """;

        assertThatThrownBy(() -> validate(csv, StandardCharsets.UTF_8, COLUMNS))
            .isInstanceOfSatisfying(MigrationException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_UNREADABLE);
                assertThat(exception.getMessage()).doesNotContain("P00000002", "합성 오류 셀");
            });
    }

    @Test
    @DisplayName("머리글과 빈 줄을 제외하고 인용된 여러 줄은 데이터 행 하나로 센다")
    void acceptsExactlyTheMaximumNumberOfLogicalRows() {
        String csv = """
            code,name,price,memo
            P00000001,첫 상품,1000,"첫 줄
            둘째 줄"

            P00000002,다음 상품,2000,메모
            """;

        assertThat(processor.validate(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, COLUMNS, 2))
            .isEqualTo(new Cafe24ProductPreflightInfo(2, 2, 0, Map.of(), List.of()));
    }

    @Test
    @DisplayName("행 상한을 초과하는 첫 레코드에서 파일 오류를 내고 일부 보고서는 반환하지 않는다")
    void rejectsTheFirstRowOverTheLimit() {
        String csv = """
            code,name,price
            P00000001,정상 합성 상품,1000
            P00000002,초과 합성 상품,2000
            P00000003,"깨진 뒷부분
            """;

        assertThatThrownBy(() ->
            processor.validate(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, COLUMNS, 1))
            .isInstanceOfSatisfying(MigrationException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(MigrationErrorCode.SOURCE_ROW_LIMIT_EXCEEDED);
                assertThat(exception.getErrorCode().getCode()).isEqualTo("MIGRATION_003");
                assertThat(exception.getMessage()).doesNotContain("P00000002", "초과 합성 상품", "깨진 뒷부분");
            });
    }

    private Cafe24ProductPreflightInfo validate(String csv, Charset charset, Cafe24ProductColumns columns) {
        return processor.validate(new ByteArrayInputStream(csv.getBytes(charset)), charset, columns);
    }
}
