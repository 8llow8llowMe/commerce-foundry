package com.commercefoundry.domainlayer.conversation.application.port.out.query;

import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedback;
import java.time.Instant;

public record CsMessageFeedbackQueryResult(CsMessageFeedback feedback, Instant createdAt) {
}
