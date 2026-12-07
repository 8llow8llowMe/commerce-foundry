package com.commercefoundry.domainlayer.aiusage.application.port.in;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse;
import java.time.Instant;
import java.time.LocalDate;

public interface SupportFaqDailyUsageUseCase {

    SupportFaqDailyUsageResponse read(LocalDate from, LocalDate to, Instant asOf);
}
