package com.commercefoundry.domainlayer.migration.application.info;

import com.commercefoundry.domainlayer.migration.domain.model.Cafe24SyntheticOptionNormalizer.SourceFile;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import java.util.List;
import java.util.Map;

/** 기본 상품 검증과 합성 옵션 정규화의 원본 값 없는 대조 결과. */
public record Cafe24ProductOptionPreflightInfo(Cafe24ProductPreflightInfo products, OptionReport options) {

    public record OptionReport(
        int inspectedSkuRows,
        int normalizedProducts,
        int normalizedSkus,
        Map<MigrationIssueCode, Integer> issueCounts,
        List<OptionIssue> issues
    ) {

        public OptionReport {
            issueCounts = Map.copyOf(issueCounts);
            issues = List.copyOf(issues);
        }
    }

    public record OptionIssue(SourceFile sourceFile, int rowNumber, String field, MigrationIssueCode code) {

    }
}
