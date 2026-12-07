package com.commercefoundry.domainlayer.salesreport.application.port.in;

import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportGeneratedEvent;
import java.util.Optional;

public interface SalesReportReadyEventUseCase {

    Optional<SalesReportGeneratedEvent> findAfterSuccess(long jobId);
}
