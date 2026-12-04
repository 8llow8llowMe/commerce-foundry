package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import java.time.Instant;

public interface ConversationMetricsInternalUseCase {
    ConversationMetricsInternalResponse read(Instant from, Instant to, Instant asOf);
}
