package com.commercefoundry.domainlayer.salesreport.adapter.out.persistence;

import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyPaymentMethodEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailyProductEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.entity.SalesDailySummaryEntity;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyPaymentMethodRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailyProductRepository;
import com.commercefoundry.domainlayer.salesreport.adapter.out.persistence.repository.SalesDailySummaryRepository;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesDailyReportRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 날짜 단위 통째 교체 — 세 테이블에서 그 날짜 행을 bulk DELETE 한 문장씩 지우고 새 행을 넣는다. 호출자(Processor)의 트랜잭션 안에서만 돈다.
 * 같은 날짜를 두 실행이 동시에 교체하면 늦은 쪽이 uk 위반으로 실패하고(트랜잭션 전체 롤백), 작업 엔진이 재시도한다 — 반쯤 섞인 날짜는 남지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SalesDailyReportRepositoryAdapter implements SalesDailyReportRepositoryPort {

    private final SalesDailySummaryRepository summaries;
    private final SalesDailyProductRepository products;
    private final SalesDailyPaymentMethodRepository paymentMethods;
    private final SnowflakeIdGenerator ids;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void replace(SalesDailyReport report) {
        summaries.deleteAllOfDate(report.salesDate());
        products.deleteAllOfDate(report.salesDate());
        paymentMethods.deleteAllOfDate(report.salesDate());
        summaries.saveAll(report.summaries().stream().map(row -> SalesDailySummaryEntity.of(ids.generateId(), report, row)).toList());
        products.saveAll(report.products().stream().map(row -> SalesDailyProductEntity.of(ids.generateId(), report, row)).toList());
        paymentMethods.saveAll(report.paymentMethods().stream().map(row -> SalesDailyPaymentMethodEntity.of(ids.generateId(), report, row)).toList());
    }
}
