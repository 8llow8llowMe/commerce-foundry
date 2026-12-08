package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductOptionPreflightInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductOptionPreflightInfo.OptionIssue;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductOptionPreflightInfo.OptionReport;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo.RowIssue;
import com.commercefoundry.domainlayer.migration.application.port.out.MigrationSourceReaderPort;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper.Mapped;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.LocatedIssue;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.Result;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssue;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import com.commercefoundry.domainlayer.migration.domain.model.SourceRow;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 카페24 상품 CSV의 모든 데이터 행을 검증해 보고서로 반환한다. */
@Component
@RequiredArgsConstructor
public class Cafe24ProductPreflightProcessor {

    static final int SYNTHETIC_MAX_ROWS = 1_000;
    static final List<String> SYNTHETIC_OPTION_GROUPS_V1 = List.of("색상", "크기");
    static final Cafe24ProductColumns SYNTHETIC_COLUMNS_V1 =
        new Cafe24ProductColumns("productCode", "name", "salePrice", "listPrice", "weight", WeightUnit.GRAM, "hsCode");

    private final MigrationSourceReaderPort sourceReader;

    public Cafe24ProductPreflightInfo validate(InputStream input, Charset charset, Cafe24ProductColumns columns) {
        return productReport(mapProducts(sourceReader.read(input, charset, requiredColumns(columns)), columns));
    }

    public Cafe24ProductPreflightInfo validate(InputStream input, Charset charset, Cafe24ProductColumns columns, int maxRows) {
        return productReport(mapProducts(sourceReader.read(input, charset, requiredColumns(columns), maxRows), columns));
    }

    /**
     * 두 합성 파일에 각각 행 상한을 적용해 기본 상품 검사와 옵션 결과를 반환한다.
     * 상품 파일이 실패하면 SKU 파일을 열어 읽지 않으므로 두 스트림의 수명은 호출자가 함께 관리한다.
     */
    public Cafe24ProductOptionPreflightInfo validateWithOptions(
        InputStream productInput, InputStream skuInput, Charset charset, Cafe24ProductColumns columns, List<String> groupColumns, int maxRows
    ) {
        return reconcile(productInput, skuInput, charset, columns, groupColumns, maxRows).report();
    }

    Reconciliation reconcileImportable(Charset charset, byte[] products, byte[] skus) {
        var reconciled = reconcile(new ByteArrayInputStream(products), new ByteArrayInputStream(skus),
            charset, SYNTHETIC_COLUMNS_V1, SYNTHETIC_OPTION_GROUPS_V1, SYNTHETIC_MAX_ROWS);
        if (reconciled.products().isEmpty() || reconciled.hasRejection()) {
            throw new MigrationException(MigrationErrorCode.IMPORT_PLAN_REJECTED);
        }
        return reconciled;
    }

    Reconciliation reconcile(
        InputStream productInput, InputStream skuInput, Charset charset, Cafe24ProductColumns columns, List<String> groupColumns, int maxRows
    ) {
        Cafe24SyntheticOptionNormalizer normalizer = new Cafe24SyntheticOptionNormalizer(groupColumns);
        List<SourceRow> productRows = readForReconciliation(productInput, charset, requiredColumns(columns), maxRows);
        List<SourceRow> skuRows = readForReconciliation(skuInput, charset, normalizer.requiredColumns(), maxRows);
        List<Mapped> products = mapProducts(productRows, columns);
        return new Reconciliation(products, normalizer.normalizeMappedProducts(products, skuRows), skuRows.size());
    }

    private List<SourceRow> readForReconciliation(InputStream input, Charset charset, List<String> required, int maxRows) {
        try {
            return sourceReader.read(input, charset, required, maxRows);
        } catch (MigrationException exception) {
            // 파서 예외 메시지가 입력을 포함할 수 있다. 검사 경계에서는 안전한 코드만 반환한다.
            throw new MigrationException(exception.getErrorCode());
        }
    }

    private static List<Mapped> mapProducts(List<SourceRow> rows, Cafe24ProductColumns columns) {
        Cafe24ProductRowMapper mapper = new Cafe24ProductRowMapper(columns);
        return rows.stream().map(mapper::map).toList();
    }

    private static List<String> requiredColumns(Cafe24ProductColumns columns) {
        return List.of(columns.productCode(), columns.name(), columns.salePrice());
    }

    private static Cafe24ProductPreflightInfo productReport(List<Mapped> rows) {
        Map<MigrationIssueCode, Integer> issueCounts = new EnumMap<>(MigrationIssueCode.class);
        List<RowIssue> issues = new ArrayList<>();
        int rejectedRows = 0;

        for (Mapped mapped : rows) {
            if (mapped.record() == null) {
                rejectedRows++;
            }
            for (MigrationIssue issue : mapped.issues()) {
                issues.add(new RowIssue(issue.rowNumber(), issue.field(), issue.code()));
                issueCounts.merge(issue.code(), 1, Integer::sum);
            }
        }

        return new Cafe24ProductPreflightInfo(rows.size(), rows.size() - rejectedRows, rejectedRows, issueCounts, issues);
    }

    private static OptionReport optionReport(Result options, int inspectedSkuRows) {
        Map<MigrationIssueCode, Integer> issueCounts = new EnumMap<>(MigrationIssueCode.class);
        List<OptionIssue> issues = new ArrayList<>();
        for (LocatedIssue located : options.locatedIssues()) {
            MigrationIssue issue = located.issue();
            issues.add(new OptionIssue(located.sourceFile(), issue.rowNumber(), issue.field(), issue.code()));
            issueCounts.merge(issue.code(), 1, Integer::sum);
        }
        int normalizedSkus = options.products().stream().mapToInt(product -> product.skus().size()).sum();
        return new OptionReport(inspectedSkuRows, options.products().size(), normalizedSkus, issueCounts, issues);
    }
    record Reconciliation(List<Mapped> products, Result options, int inspectedSkuRows) {

        Cafe24ProductOptionPreflightInfo report() {
            return new Cafe24ProductOptionPreflightInfo(productReport(products), optionReport(options, inspectedSkuRows));
        }

        boolean hasRejection() {
            return products.stream().flatMap(product -> product.issues().stream()).anyMatch(issue -> issue.code().rejects())
                || options.locatedIssues().stream().anyMatch(issue -> issue.issue().code().rejects());
        }

        @Override
        public String toString() {
            return "Reconciliation[redacted]";
        }
    }
}
