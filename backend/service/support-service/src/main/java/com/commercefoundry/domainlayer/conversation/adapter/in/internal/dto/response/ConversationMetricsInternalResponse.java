package com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;

/** 건수 0은 관측 범위에 일치하는 기록이 없음을, null은 지표가 미산출임을 뜻한다. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ConversationMetricsInternalResponse(
    Instant from,
    Instant to,
    Instant asOf,
    long receivedCount,
    long handoffRequestedCount,
    BigDecimal handoffRate,
    long terminalCount,
    long resolvedCount,
    long closedCount,
    long unconfirmedAiClosureCandidateCount,
    Long unconfirmedClosureCount,
    BigDecimal automaticResolutionRate,
    BigDecimal recontactRate
) {
}
