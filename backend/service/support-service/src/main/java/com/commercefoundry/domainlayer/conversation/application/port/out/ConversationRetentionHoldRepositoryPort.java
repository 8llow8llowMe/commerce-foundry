package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHold;
import java.util.List;

/** 대화별 보존 보류(#470). 쓰기는 대화 행을 잠근 트랜잭션에서만 부른다 — 정리와의 순서는 그 잠금이 정한다. */
public interface ConversationRetentionHoldRepositoryPort {

    /** 그 대화의 보류 전부를 최근 것부터. 걸려 있는 보류는 많아야 하나다. */
    List<ConversationRetentionHold> findByConversationId(long conversationId);

    /** 같은 대화에 걸린 보류가 이미 있어 유니크에 걸리면 SUPPORT_032, 읽은 뒤 바뀐 보류면 SUPPORT_013 이다. */
    ConversationRetentionHold saveAndFlush(ConversationRetentionHold hold);
}
