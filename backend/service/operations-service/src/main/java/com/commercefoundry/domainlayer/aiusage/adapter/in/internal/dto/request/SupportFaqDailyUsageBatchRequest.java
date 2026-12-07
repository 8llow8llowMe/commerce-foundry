package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.aiusage.application.command.SupportFaqDailyCostDay;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record SupportFaqDailyUsageBatchRequest(@NotEmpty @Size(max = 31) List<@NotNull @Valid Day> days) {

    public record Day(@NotNull LocalDate calledDate, @NotNull Instant asOf) {
    }

    public List<SupportFaqDailyCostDay> toQuery() {
        return days.stream().map(day -> new SupportFaqDailyCostDay(day.calledDate(), day.asOf())).toList();
    }
}
