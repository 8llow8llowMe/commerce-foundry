package com.commercefoundry.domainlayer.aiusage.application.command;

import java.time.Instant;
import java.time.LocalDate;

public record SupportFaqDailyCostDay(LocalDate calledDate, Instant asOf) {
}
