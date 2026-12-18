package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.MessageAppendInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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

    /** Facade가 같은 트랜잭션에서 확인한 자격으로 대화를 잠근다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Conversation lockCurrent(MessageAppendInfo write, Long memberId, GuestSessionIdentity guest) {
        if (!write.inserted()) {
            return null;
        }
        long id = write.message().conversationId();
        Conversation conversation = memberId != null ? messages.lockForMember(id, memberId) : messages.lockForGuest(id, guest);
        return canReadFacts(conversation, write) ? conversation : null;
    }

    private boolean canReadFacts(Conversation conversation, MessageAppendInfo write) {
        var expected = write.message();
        // 민감 정보 원문이 있던 턴(#471)은 비회원 이관이 꺼져 AI_ACTIVE 로 남아도 공개 근거를 열지 않는다
        if (write.sensitiveContent() || conversation.id() != expected.conversationId() || conversation.status() != ConversationStatus.AI_ACTIVE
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
