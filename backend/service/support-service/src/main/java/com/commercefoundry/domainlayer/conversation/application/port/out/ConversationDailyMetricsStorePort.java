package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.LocalDate;
import java.util.List;

public interface ConversationDailyMetricsStorePort {

    List<ConversationDailyMetrics> findByDateRange(LocalDate from, LocalDate to);

    /** 기준일당 한 행을 저장한다. 기존 관측 기준 시각이 더 최신이면 그 행을 보존한다. */
    ConversationDailyMetrics replaceUnlessNewer(ConversationDailyMetrics snapshot);
}
