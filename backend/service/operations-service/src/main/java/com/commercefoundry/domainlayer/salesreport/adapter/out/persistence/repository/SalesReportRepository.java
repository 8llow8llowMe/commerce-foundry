package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * 매출 리포트. 목록은 결과 JSON 없이 생성자 결과로 읽고 아이디 내림차순이다 — 전체는 PK, 단위별은 {@code idx_sales_report_period_type_id}.
 * 생성자 결과라 count 질의를 따로 적는다.
 */
public interface SalesReportRepository extends JpaRepository<SalesReportEntity, Long> {

    boolean existsByIdAndJobId(long id, long jobId);

    Optional<SalesReportEntity> findFirstByJobIdAndGenerationSourceAndPeriodTypeAndStartDateAndEndDateOrderByIdAsc(
        long jobId, SalesReport.Source source, SalesReportPeriod.Type periodType, LocalDate startDate, LocalDate endDate
    );

    @Query(
        value = "select new com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult("
            + "r.id, r.periodType, r.startDate, r.endDate, r.generationSource, r.jobId, r.definitionVersion, r.generatedAt)"
            + " from SalesReportEntity r order by r.id desc",
        countQuery = "select count(r) from SalesReportEntity r"
    )
    Page<SalesReportSummaryQueryResult> findSummaryPage(Pageable pageable);

    @Query(
        value = "select new com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult("
            + "r.id, r.periodType, r.startDate, r.endDate, r.generationSource, r.jobId, r.definitionVersion, r.generatedAt)"
            + " from SalesReportEntity r where r.periodType = :periodType order by r.id desc",
        countQuery = "select count(r) from SalesReportEntity r where r.periodType = :periodType"
    )
    Page<SalesReportSummaryQueryResult> findSummaryPageByPeriodType(SalesReportPeriod.Type periodType, Pageable pageable);
}
