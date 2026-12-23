package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationOpenCommand;

public interface ConversationWebUseCase {
    /** 열린 대화 가져오기 또는 만들기 (#470 B2b-2) — 소유자당 열린 대화는 하나다. */
    ConversationWebResponses.Detail open(Long memberId, String guestToken, ConversationOpenCommand command);
    ConversationWebResponses.Detail get(long conversationId, Long memberId, String guestToken);
    ConversationWebResponses.MessagePage messages(long conversationId, Long memberId, String guestToken, long cursor, int size);
    ConversationWebResponses.Message append(long conversationId, Long memberId, String guestToken, String key, String content);
    ConversationWebResponses.AppendedMessage appendWithFaq(long conversationId, Long memberId, String guestToken, String key, String content, boolean includeFaqAnswer);
    ConversationWebResponses.Detail requestHandoff(long conversationId, Long memberId, String guestToken);
    ConversationWebResponses.Detail cancelHandoff(long conversationId, Long memberId, String guestToken);
    /** 마지막 공개 AI 답변으로 해결됐다는 고객 확인(#1783). 같은 답변의 재요청은 무변경이다. */
    ConversationWebResponses.Detail confirmResolved(long conversationId, Long memberId, String guestToken, long answerMessageId);
}
