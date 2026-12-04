package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.Instant;
import java.time.LocalDate;

public interface ConversationDailyMetricsUseCase {

    /** 서울 기준일을 재집계한다. 더 최신 기준 시각이 이미 저장돼 있으면 그 스냅숏을 반환한다. */
    ConversationDailyMetrics rebuild(LocalDate metricDate, Instant asOf);
}
