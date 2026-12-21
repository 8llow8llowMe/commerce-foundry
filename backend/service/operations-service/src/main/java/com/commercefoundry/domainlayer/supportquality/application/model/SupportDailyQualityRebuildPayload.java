package com.commercefoundry.domainlayer.supportquality.application.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** 등록에서 고정한 기준일과 기준 시각. 재시도에서도 같은 값을 보낸다. */
public record SupportDailyQualityRebuildPayload(
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate metricDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) Instant asOf
) {
    public SupportDailyQualityRebuildPayload {
        Objects.requireNonNull(metricDate, "metricDate");
        Objects.requireNonNull(asOf, "asOf");
    }
}
