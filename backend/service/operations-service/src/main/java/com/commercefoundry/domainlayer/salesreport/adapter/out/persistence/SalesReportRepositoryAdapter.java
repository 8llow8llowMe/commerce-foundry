package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyPaymentMethodEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailySummaryEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesReportEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyPaymentMethodRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyProductRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailySummaryRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesReportRepository;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportRecoveryConflictException;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesDailyRowsQueryResult;
import com.commercefoundry.domainlayer.salesreport.application.port.out.query.SalesReportSummaryQueryResult;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReport;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * 매출 리포트 저장 · 목록 · 상세와, 리포트가 합산하는 일별 요약 읽기. 일별 요약은 테이블마다 질의 한 번이다 — 날짜마다 부르지 않는다.
 * 상품은 DB 에서 (통화, 상품, 이름, 최상위 카테고리)로 묶어 읽는다.
 */
@Component
@RequiredArgsConstructor
public class SalesReportRepositoryAdapter implements SalesReportRepositoryPort {

    private final SalesReportRepository reports;
    private final SalesDailySummaryRepository summaries;
    private final SalesDailyProductRepository products;
    private final SalesDailyPaymentMethodRepository paymentMethods;

    @Override
    public void insert(SalesReport report, boolean recoveryReceipt) {
        SalesReportEntity entity = SalesReportEntity.of(report, recoveryReceipt);
        if (!recoveryReceipt) {
            reports.save(entity);
            return;
        }
        try {
            reports.saveAndFlush(entity);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getCause() instanceof ConstraintViolationException constraint
                && SalesReportEntity.RECOVERY_RECEIPT_CONSTRAINT.equalsIgnoreCase(constraint.getConstraintName())) {
                throw new SalesReportRecoveryConflictException(failure);
            }
            throw failure;
        }
    }

    @Override
    public Optional<SalesReport> findScheduled(long jobId, SalesReportPeriod period) {
        return reports.findFirstByJobIdAndGenerationSourceAndPeriodTypeAndStartDateAndEndDateOrderByIdAsc(
            jobId, SalesReport.Source.SCHEDULED, period.type(), period.startDate(), period.endDate()
        ).map(SalesReportEntity::toDomain);
    }

    @Override
    public Optional<SalesReport> findById(long reportId) {
        return reports.findById(reportId).map(SalesReportEntity::toDomain);
    }

    @Override
    public boolean existsByIdAndJobId(long reportId, long jobId) {
        return reports.existsByIdAndJobId(reportId, jobId);
    }

    @Override
    public Page<SalesReportSummaryQueryResult> findSummaryPage(SalesReportPeriod.Type periodType, int page, int size) {
        PageRequest pageable = PageRequest.of(page, size);
        return periodType == null ? reports.findSummaryPage(pageable) : reports.findSummaryPageByPeriodType(periodType, pageable);
    }

    @Override
    public SalesDailyRowsQueryResult readDailyRows(LocalDate from, LocalDate to) {
        List<SalesDailyRowsQueryResult.ProductTotal> productTotals = products.sumProductsBetween(from, to).stream()
            .map(SalesReportRepositoryAdapter::toProductTotal)
            .toList();
        List<SalesDailyRowsQueryResult.PaymentMethod> methodRows = paymentMethods.findAllBySalesDateBetween(from, to).stream()
            .map(SalesReportRepositoryAdapter::toPaymentMethod)
            .toList();
        return new SalesDailyRowsQueryResult(findDailySummaries(from, to), productTotals, methodRows, products.findTruncatedDatesBetween(from, to));
    }

    @Override
    public List<SalesDailyRowsQueryResult.Summary> findDailySummaries(LocalDate from, LocalDate to) {
        return summaries.findAllBySalesDateBetween(from, to).stream()
            .map(SalesReportRepositoryAdapter::toSummary)
            .toList();
    }

    private static SalesDailyRowsQueryResult.Summary toSummary(SalesDailySummaryEntity row) {
        return new SalesDailyRowsQueryResult.Summary(row.getSalesDate(), row.getCurrency(), row.getShippingScope(), row.getPaidOrderCount(), row.getGrossAmount(),
            row.getRefundedAmount(), row.getNetAmount(), row.getCancellationOrderCount(), row.getReturnOrderCount(), row.getDefinitionVersion());
    }

    private static SalesDailyRowsQueryResult.ProductTotal toProductTotal(SalesDailyProductRepository.ProductTotalView row) {
        return new SalesDailyRowsQueryResult.ProductTotal(row.getCurrency(), row.getProductId(), row.getProductName(), row.getRootCategoryId(),
            row.getRootCategoryName(), row.getQuantity(), row.getLineAmount(), row.getOrderCount(), row.getLastSalesDate());
    }

    private static SalesDailyRowsQueryResult.PaymentMethod toPaymentMethod(SalesDailyPaymentMethodEntity row) {
        return new SalesDailyRowsQueryResult.PaymentMethod(row.getSalesDate(), row.getCurrency(), row.getMethod(), row.getApprovalCount(),
            row.getGrossApprovedAmount());
    }
}
