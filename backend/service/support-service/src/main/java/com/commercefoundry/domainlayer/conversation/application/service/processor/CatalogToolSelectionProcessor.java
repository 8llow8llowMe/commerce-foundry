package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.port.out.CatalogToolSelectionPort;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** 모델은 도구 이름만 고르고, 도구 인수의 상품은 서버가 채운다. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"support.ai.enabled", "support.catalog-answer.enabled"}, havingValue = "true")
public class CatalogToolSelectionProcessor {

    /** 이보다 긴 글은 한 가지 질문으로 보지 않고 모델에 보내지 않는다. */
    static final int MAX_QUESTION_LENGTH = 500;

    private final CatalogToolSelectionPort model;

    public Optional<AiToolCall> select(long conversationId, long sourceCustomerMessageId, String maskedQuestion, long approvedProductId) {
        if (maskedQuestion.length() > MAX_QUESTION_LENGTH) {
            return Optional.empty();
        }
        return model.select(conversationId, sourceCustomerMessageId, maskedQuestion, PublicCatalogFactToolProcessor.options())
            .map(tool -> new AiToolCall("catalog-" + sourceCustomerMessageId, tool, "{\"productId\":\"" + approvedProductId + "\"}"));
    }
}
