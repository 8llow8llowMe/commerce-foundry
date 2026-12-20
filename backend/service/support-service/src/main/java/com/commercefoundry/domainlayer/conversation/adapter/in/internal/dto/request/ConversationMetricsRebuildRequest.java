package com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.support.ConversationMetricsTimestamp;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import tools.jackson.databind.JsonNode;

public record ConversationMetricsRebuildRequest(LocalDate metricDate, Instant asOf) {

    public static final String INVALID_REQUEST_CODE = ConversationErrorCode.INVALID_REQUEST.getCode();

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public static ConversationMetricsRebuildRequest fromJson(
        @JsonProperty(value = "metricDate", required = true) JsonNode metricDate,
        @JsonProperty(value = "asOf", required = true) JsonNode asOf
    ) {
        String dateText = requireString(metricDate, "metricDate");
        LocalDate date = LocalDate.parse(dateText);
        if (dateText.length() != 10 || date.getYear() < 1 || date.getYear() > 9999) {
            throw new IllegalArgumentException("집계 날짜는 0001년부터 9999년까지의 ISO 날짜여야 합니다.");
        }

        Instant cutoff = OffsetDateTime.parse(requireString(asOf, "asOf")).toInstant();
        if (ConversationMetricsTimestamp.outsideTimestampRange(cutoff)) {
            throw new IllegalArgumentException("관측 기준 시각이 허용 범위를 벗어났습니다.");
        }
        return new ConversationMetricsRebuildRequest(date, cutoff);
    }

    private static String requireString(JsonNode value, String field) {
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException("%s는 JSON 문자열이어야 합니다.".formatted(field));
        }
        return value.asString();
    }
}
