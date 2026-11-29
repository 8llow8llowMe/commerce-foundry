package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;

/**
 * 상담원 이관 요청을 다른 서비스(operations 알림, #471-B2)에 알린다. 이관 전이와 같은 트랜잭션에서 부른다 — 롤백되면 알림도 나가지 않는다.
 */
public interface ConversationHandoffEventPort {

    /**
     * @param handoffId 이번 이관의 전이 기록 아이디({@code support_conversation_event.id}) — 받는 쪽 멱등 키(대화 아이디 + 이관 회차)
     * @param event     HANDOFF_REQUESTED 전이 기록
     */
    void handoffRequested(long handoffId, ConversationEvent event);
}
