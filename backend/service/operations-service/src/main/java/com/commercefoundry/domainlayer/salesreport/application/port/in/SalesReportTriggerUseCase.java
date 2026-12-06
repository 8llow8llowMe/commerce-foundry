package com.commercefoundry.domainlayer.salesreport.application.port.in;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import java.time.Instant;

/** 기준 시각에 끝난 매출 리포트 기간을 작업으로 등록하는 내부 진입점. */
public interface SalesReportTriggerUseCase {

    /** 락 경합 시에는 같은 기준 시각으로 다시 호출할 수 있다. */
    Registration trigger(Instant referenceAt, SalesReportPeriod.Type periodType);

    enum Registration {
        REGISTERED,
        ALREADY_REGISTERED,
        BUSY
    }
}
