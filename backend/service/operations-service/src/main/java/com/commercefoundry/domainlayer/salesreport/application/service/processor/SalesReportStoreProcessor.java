package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportInfo;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportContent;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CategoryTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.CurrencyTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesRangeTotals.ProductTotal;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 매출 리포트 저장소 경계 — 메서드마다 짧은 트랜잭션이다. 작업 핸들러({@link SalesReportJobProcessor})는 트랜잭션 밖에서 불려 이것으로 읽고 쓴다
 * 생성에 쓰는 당기·직전 기간의 요약은 같은 읽기 스냅숏을 사용한다.
 */
@Component
@RequiredArgsConstructor
public class SalesReportStoreProcessor {

    private final SalesReportRepositoryPort repository;
    private final ObjectMapper mapper;

    /** 여러 SELECT가 같은 커밋 시점을 보도록 생성에 필요한 행만 짧게 읽는다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public GenerationRows readGenerationRows(SalesReportPeriod period) {
        SalesReportPeriod previous = period.previous();
        return new GenerationRows(repository.readDailyRows(period.startDate(), period.endDate()),
            repository.findDailySummaries(previous.startDate(), previous.endDate()));
    }

    public record GenerationRows(SalesDailyRowsQueryResult current, List<SalesDailyRowsQueryResult.Summary> previousSummaries) {

        public GenerationRows {
            previousSummaries = List.copyOf(previousSummaries);
        }
    }

    /**
     * 임의 날짜 범위의 합 — 리포트를 저장하지 않고 같은 계산({@link SalesReportContent#assemble})으로 만든다. 범위 상한은 부르는 쪽이 정한다.
     * 기간 단위는 직전 기간을 구할 때만 쓰이고 그 비교는 버리므로 {@code DAILY} 로 둔다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public SalesRangeTotals readRangeTotals(LocalDate startDate, LocalDate endDate, ZoneId zone) {
        var range = new SalesReportPeriod(SalesReportPeriod.Type.DAILY, startDate, endDate);
        var content = SalesReportContent.assemble(range, zone, repository.readDailyRows(startDate, endDate), List.of(), false);
        return new SalesRangeTotals(startDate, endDate, content.currencies().stream().map(SalesReportStoreProcessor::toCurrencyTotal).toList(),
            content.missingDates().stream().map(LocalDate::parse).toList(), content.truncatedDates().stream().map(LocalDate::parse).toList());
    }

    private static CurrencyTotal toCurrencyTotal(SalesReportContent.CurrencySection section) {
        var products = section.topProducts().stream()
            .map(row -> new ProductTotal(SalesReportTopProductFact.displayName(row.productName()), row.quantity(), row.lineAmount())).toList();
        var categories = section.categories().stream().map(row -> new CategoryTotal(
            row.classified() ? SalesReportTopProductFact.displayName(row.rootCategoryName()) : "", row.classified(), row.quantity(), row.lineAmount())).toList();
        return new CurrencyTotal(CurrencyCode.valueOf(section.currency()), section.totals().netAmount(), section.totals().orderCount(), products, categories);
    }

    @Transactional
    public SalesReport save(SalesReport report, boolean recoveryReceipt) {
        repository.insert(report, recoveryReceipt);
        return report;
    }

    @Transactional(readOnly = true)
    public Optional<SalesReport> findScheduled(long jobId, SalesReportPeriod period) {
        return repository.findScheduled(jobId, period);
    }

    /** 확정 성공 결과가 가리키는 리포트가 이 작업에 속할 때만 식별자를 제공한다. */
    @Transactional(readOnly = true)
    public Optional<Long> findJobResultReportId(long jobId, String resultJson) {
        return parseJobResultReportId(resultJson).filter(reportId -> repository.existsByIdAndJobId(reportId, jobId));
    }

    /** 확정 결과를 만드는 데 쓰인 저장 리포트만 반환한다. */
    @Transactional(readOnly = true)
    public Optional<SalesReport> findForJobResult(long jobId, String resultJson) {
        return parseJobResultReportId(resultJson).flatMap(repository::findById)
            .filter(report -> Long.valueOf(jobId).equals(report.jobId()));
    }

    /** 작업 엔진 결과에서 저장 리포트의 정규 식별자만 읽는다. */
    public Optional<Long> parseJobResultReportId(String resultJson) {
        if (resultJson == null) {
            return Optional.empty();
        }
        try {
            JsonNode result = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(resultJson);
            JsonNode id = result == null ? null : result.get("reportId");
            if (id == null || !id.isString() || !id.stringValue().matches("[1-9][0-9]{0,18}")) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(id.stringValue()));
        } catch (JacksonException | NumberFormatException exception) {
            return Optional.empty();
        }
    }

    /** 최신순 한 페이지 — 결과 JSON 없이. */
    @Transactional(readOnly = true)
    public Page<SalesReportInfo> findPage(SalesReportPeriod.Type periodType, int page, int size) {
        return repository.findSummaryPage(periodType, page, size).map(SalesReportStoreProcessor::toItem);
    }

    /** 상세 — 저장한 결과 JSON 을 그대로 읽어 싣는다. 없으면 {@code SALES_REPORT_001}. */
    @Transactional(readOnly = true)
    public SalesReportInfo get(long reportId) {
        SalesReport report = repository.findById(reportId).orElseThrow(() -> new SalesReportException(SalesReportErrorCode.NOT_FOUND_REPORT));
        JsonNode result = mapper.readTree(report.resultJson());
        List<String> notices = new ArrayList<>();
        result.path("notices").forEach(line -> notices.add(line.asString()));
        return new SalesReportInfo(report.id(), report.period().type(), report.period().startDate(), report.period().endDate(), report.source(),
            report.jobId(), report.definitionVersion(), report.generatedAt(), result, notices);
    }

    private static SalesReportInfo toItem(SalesReportSummaryQueryResult row) {
        return new SalesReportInfo(row.reportId(), row.periodType(), row.startDate(), row.endDate(), row.source(), row.jobId(), row.definitionVersion(),
            row.generatedAt(), null, List.of());
    }
}
