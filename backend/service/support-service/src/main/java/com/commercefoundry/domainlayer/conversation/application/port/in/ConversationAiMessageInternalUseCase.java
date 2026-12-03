package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.application.info.AiMessageStoredInfo;

/**
 * 신뢰되는 서버 코드에만 제공하는 AI 응답 저장 계약(#470).
 * 호출자는 인증된 회원 또는 비회원 자격을 사용한다. 상담원 수락 뒤에는 기존 저장 건도 재생하지 않는다.
 */
public interface ConversationAiMessageInternalUseCase {
    AiMessageStoredInfo appendAiForMember(long conversationId, long memberId, long sourceCustomerMessageId, String rawContent);

    AiMessageStoredInfo appendAiForGuest(long conversationId, String token, long sourceCustomerMessageId, String rawContent);

    /** #472 피드백 등록이 참조할 표식. 호출자가 먼저 운영자 권한과 대상 대화 접근을 검증한다. */
    boolean isAiMessageInConversation(long conversationId, long messageId);
}
