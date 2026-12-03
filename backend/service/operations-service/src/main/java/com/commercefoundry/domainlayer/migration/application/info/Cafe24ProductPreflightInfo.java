package com.commercefoundry.domainlayer.migration.application.info;

import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import java.util.List;
import java.util.Map;

/**
 * 상품 CSV 사전 검증 결과. 통과 건수에는 경고만 있는 행을 포함한다.
 * 이슈는 원본 순서대로 담으며 원본 상품코드와 셀 값은 담지 않는다.
 */
public record Cafe24ProductPreflightInfo(
    int inspectedRows,
    int acceptedRows,
    int rejectedRows,
    Map<MigrationIssueCode, Integer> issueCounts,
    List<RowIssue> issues
) {

    public Cafe24ProductPreflightInfo {
        issueCounts = Map.copyOf(issueCounts);
        issues = List.copyOf(issues);
    }

    public record RowIssue(int rowNumber, String field, MigrationIssueCode code) {

    }
}
