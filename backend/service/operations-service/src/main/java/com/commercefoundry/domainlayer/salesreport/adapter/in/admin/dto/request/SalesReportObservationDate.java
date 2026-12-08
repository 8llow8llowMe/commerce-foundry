package com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.request;

import java.time.LocalDate;

/** 정기 관측 API의 날짜 파라미터. Spring MVC가 문자열을 valueOf로 변환한다. */
public record SalesReportObservationDate(LocalDate value) {

    public static SalesReportObservationDate valueOf(String value) {
        if (value.length() != 10) {
            throw new IllegalArgumentException("날짜 형식은 yyyy-MM-dd입니다.");
        }
        LocalDate date = LocalDate.parse(value);
        if (date.getYear() < 1) {
            throw new IllegalArgumentException("날짜의 연도는 0001부터 시작합니다.");
        }
        return new SalesReportObservationDate(date);
    }
}
