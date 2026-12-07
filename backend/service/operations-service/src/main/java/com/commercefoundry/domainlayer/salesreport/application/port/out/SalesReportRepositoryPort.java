package com.commercefoundry.domainlayer.salesreport.application.port.out;

import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;

/**
 * 매출 리포트 저장소 (operations.sales_report) 와 리포트가 합산하는 일별 요약 읽기 (sales_daily_* 세 테이블, 쓰기는 {@link SalesDailyReportRepositoryPort}).
 * 모두 호출자 Processor 의 트랜잭션 안에서 부른다.
 */
public interface SalesReportRepositoryPort {

    /** 기간이 확정된 정기 작업의 결과는 같은 작업에서 한 번만 확정한다. 다른 생성은 독립 이력이다. */
    void insert(SalesReport report, boolean recoveryReceipt);

    /** 같은 작업과 기간의 정기 결과를 읽는다. 기존 중복 이력은 가장 먼저 저장한 행을 사용한다. */
    Optional<SalesReport> findScheduled(long jobId, SalesReportPeriod period);

    Optional<SalesReport> findById(long reportId);

    /** 저장된 리포트가 지정한 작업의 행인지 확인한다. 리포트 본문은 읽지 않는다. */
    boolean existsByIdAndJobId(long reportId, long jobId);

    /**
     * 최신순(아이디 내림차순 — Snowflake 라 만든 순서) 한 페이지. 결과 JSON 은 읽지 않는다.
     *
     * @param periodType 없으면 전체
     */
    Page<SalesReportSummaryQueryResult> findSummaryPage(SalesReportPeriod.Type periodType, int page, int size);

    /** [from, to] 의 일별 요약 · 상품 합 · 결제수단 행 · 상품 행이 잘린 날짜. 테이블마다 질의 한 번이다. */
    SalesDailyRowsQueryResult readDailyRows(LocalDate from, LocalDate to);

    /** [from, to] 의 일별 요약 행만 — 직전 기간 비교용. */
    List<SalesDailyRowsQueryResult.Summary> findDailySummaries(LocalDate from, LocalDate to);
}
