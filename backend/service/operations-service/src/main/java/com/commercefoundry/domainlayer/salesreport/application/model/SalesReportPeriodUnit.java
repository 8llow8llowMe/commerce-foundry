package com.commercefoundry.domainlayer.salesreport.application.model;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;

/**
 * 어드민 요청의 기간 단위 입력 (#220 PR3b). 컨트롤러는 domain 타입을 받지 않으므로(아키텍처 규칙 H1) 이 입력 타입으로 받고 Facade 가 domain 으로 바꾼다.
 * 이름(코드)은 {@link SalesReportPeriod.Type} 과 같다.
 */
public enum SalesReportPeriodUnit {
    DAILY,
    WEEKLY,
    MONTHLY;

    public SalesReportPeriod.Type toDomain() {
        return SalesReportPeriod.Type.valueOf(name());
    }
}
