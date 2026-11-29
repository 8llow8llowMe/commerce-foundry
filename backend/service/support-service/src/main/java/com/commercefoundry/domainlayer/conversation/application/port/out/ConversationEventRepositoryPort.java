package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;
import java.util.List;

/** 대화 상태 전이 기록. 추가 · 조회만 있고 수정 · 삭제는 없다. */
public interface ConversationEventRepositoryPort {
    void append(long id, ConversationEvent event);
    List<ConversationEvent> findByConversationId(long conversationId);
}
