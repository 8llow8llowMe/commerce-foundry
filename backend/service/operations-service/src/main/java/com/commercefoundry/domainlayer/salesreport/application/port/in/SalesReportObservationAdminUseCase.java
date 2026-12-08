package com.commercefoundry.domainlayer.salesreport.application.port.in;

import com.commercefoundry.domainlayer.salesreport.adapter.in.admin.dto.response.SalesReportObservationResponse;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportPeriodUnit;
import java.time.LocalDate;

public interface SalesReportObservationAdminUseCase {

    SalesReportObservationResponse observe(SalesReportPeriodUnit period, LocalDate date);
}
