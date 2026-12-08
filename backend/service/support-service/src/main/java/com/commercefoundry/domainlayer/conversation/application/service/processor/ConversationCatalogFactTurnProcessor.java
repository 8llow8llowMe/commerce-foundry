package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 소유권 잠금이 잡힌 대화에서 공개 근거를 읽어도 되는 원본 턴만 통과시킨다. */
@Component
@RequiredArgsConstructor
public class ConversationCatalogFactTurnProcessor {

    private final ConversationMessageProcessor messages;
    private final PublicCatalogFactToolProcessor tools;

    public PublicCatalogFactToolProcessor.RegisteredTools register(long approvedProductId, ConversationLocale locale) {
        return tools.register(approvedProductId, switch (locale) {
            case KO -> Language.KO;
            case EN -> Language.EN;
        });
    }

    public boolean canReadFacts(Conversation conversation, MessageAppendInfo write) {
        var expected = write.message();
        if (conversation.id() != expected.conversationId() || conversation.status() != ConversationStatus.AI_ACTIVE
            || write.conversationVersion() == null || !Objects.equals(conversation.version(), write.conversationVersion())
            || conversation.lastSeq() != expected.seq()) {
            return false;
        }
        return messages.findSource(conversation, expected.id())
            .filter(source -> source.seq() == expected.seq())
            .filter(source -> !InquiryClassifier.classify(source.content()).requiresHuman())
            .isPresent()
            && messages.findStoredAi(conversation.id(), expected.id()).isEmpty();
    }
}
