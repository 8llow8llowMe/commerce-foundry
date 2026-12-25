package com.commercefoundry.domainlayer.salesreport.application.model;

import java.time.LocalDate;
import java.util.List;

/**
 * 기록이 없는 날 중 일별 집계가 끝난 매출 0으로 확인한 범위. 확인하지 못한 날이 하나라도 있으면 그 기간은 싣지 않는다.
 *
 * @param dates 리포트 기간에서 확인한 날짜. 리포트의 missingDates 와 순서까지 같다
 * @param previousPeriodConfirmed 기록이 없는 날이 있는 직전 기간의 모든 날짜를 확인했는지
 */
public record SalesReportZeroSales(List<LocalDate> dates, boolean previousPeriodConfirmed) {

    public static final SalesReportZeroSales NONE = new SalesReportZeroSales(List.of(), false);

    public SalesReportZeroSales {
        dates = List.copyOf(dates);
    }
}
