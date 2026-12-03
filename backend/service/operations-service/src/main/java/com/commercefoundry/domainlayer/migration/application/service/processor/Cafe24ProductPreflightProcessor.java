package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24ProductPreflightInfo.RowIssue;
import com.commercefoundry.domainlayer.migration.application.port.out.MigrationSourceReaderPort;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductRowMapper;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssue;
import com.commercefoundry.domainlayer.migration.domain.model.MigrationIssueCode;
import com.commercefoundry.domainlayer.migration.domain.model.SourceRow;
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

    private final MigrationSourceReaderPort sourceReader;

    public Cafe24ProductPreflightInfo validate(InputStream input, Charset charset, Cafe24ProductColumns columns) {
        return validate(sourceReader.read(input, charset, requiredColumns(columns)), columns);
    }

    public Cafe24ProductPreflightInfo validate(InputStream input, Charset charset, Cafe24ProductColumns columns, int maxRows) {
        return validate(sourceReader.read(input, charset, requiredColumns(columns), maxRows), columns);
    }

    private static List<String> requiredColumns(Cafe24ProductColumns columns) {
        return List.of(columns.productCode(), columns.name(), columns.salePrice());
    }

    private Cafe24ProductPreflightInfo validate(List<SourceRow> rows, Cafe24ProductColumns columns) {
        Cafe24ProductRowMapper mapper = new Cafe24ProductRowMapper(columns);
        Map<MigrationIssueCode, Integer> issueCounts = new EnumMap<>(MigrationIssueCode.class);
        List<RowIssue> issues = new ArrayList<>();
        int rejectedRows = 0;

        for (SourceRow row : rows) {
            Cafe24ProductRowMapper.Mapped mapped = mapper.map(row);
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
}
