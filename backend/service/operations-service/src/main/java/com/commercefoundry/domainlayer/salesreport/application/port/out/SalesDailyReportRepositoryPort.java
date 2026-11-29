package com.commercefoundry.domainlayer.salesreport.application.port.out;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesDailyReport;

/** 일별 매출 요약 저장소 (operations.sales_daily_summary · sales_daily_product · sales_daily_payment_method). */
public interface SalesDailyReportRepositoryPort {

    /**
     * 그 날짜의 세 테이블 행을 모두 지우고 {@code report} 의 행으로 다시 넣는다(통째 교체 — 같은 날짜를 몇 번 다시 집계해도 결과가 같다).
     * 호출자의 트랜잭션 안에서만 부른다 — 지우기와 넣기가 한 트랜잭션이어야 반쯤 빈 날짜가 보이지 않는다.
     */
    void replace(SalesDailyReport report);
}
