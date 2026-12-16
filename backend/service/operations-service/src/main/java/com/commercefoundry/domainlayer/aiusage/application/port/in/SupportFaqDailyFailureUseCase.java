package com.commercefoundry.domainlayer.aiusage.application.port.in;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyFailureResponse;
import java.time.Instant;
import java.time.LocalDate;

public interface SupportFaqDailyFailureUseCase {

    SupportFaqDailyFailureResponse read(LocalDate from, LocalDate to, Instant asOf);
}
