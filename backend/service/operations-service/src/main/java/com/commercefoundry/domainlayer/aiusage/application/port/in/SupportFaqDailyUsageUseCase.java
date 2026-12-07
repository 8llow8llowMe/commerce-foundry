package com.commercefoundry.domainlayer.aiusage.application.port.in;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageBatchResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse;
import com.commercefoundry.domainlayer.aiusage.application.command.SupportFaqDailyCostDay;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface SupportFaqDailyUsageUseCase {

    SupportFaqDailyUsageResponse read(LocalDate from, LocalDate to, Instant asOf);

    SupportFaqDailyUsageBatchResponse readByDay(List<SupportFaqDailyCostDay> days);
}
