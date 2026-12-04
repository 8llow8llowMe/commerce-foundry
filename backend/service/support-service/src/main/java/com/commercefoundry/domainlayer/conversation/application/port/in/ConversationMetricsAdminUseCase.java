package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import java.time.LocalDate;

public interface ConversationMetricsAdminUseCase {

    ConversationMetricsAdminResponse readDaily(LocalDate from, LocalDate to);
}
