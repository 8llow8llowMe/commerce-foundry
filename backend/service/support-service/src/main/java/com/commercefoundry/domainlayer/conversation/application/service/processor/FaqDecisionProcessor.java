package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
public class FaqDecisionProcessor {

    private final FaqDecisionPort model;

    public boolean requiresHumanReview(String customerContent) {
        return InquiryClassifier.classify(customerContent).requiresHuman();
    }

    public boolean permitsAnswer(long conversationId, long sourceCustomerMessageId, String publishedTitle) {
        return model.permitsAnswer(conversationId, sourceCustomerMessageId, publishedTitle);
    }
}
