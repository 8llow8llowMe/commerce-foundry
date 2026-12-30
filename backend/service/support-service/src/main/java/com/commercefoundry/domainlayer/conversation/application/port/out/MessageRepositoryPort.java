package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.application.model.MessageAudience;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.MessageQueryResult;
import com.commercefoundry.domainlayer.conversation.domain.model.Message;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MessageRepositoryPort {
    Optional<Message> findByConversationIdAndClientMessageId(long conversationId, String clientMessageId);
    Optional<Message> findByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);
    Optional<Message> findByConversationIdAndSourceCustomerMessageId(long conversationId, long sourceCustomerMessageId);
    boolean existsByIdAndConversationIdAndAuthorType(long id, long conversationId, MessageAuthorType authorType);

    /** 보존 기간이 지나 본문을 지운 메시지(#470)가 그 대화에 하나라도 있는지. */
    boolean existsErasedContent(long conversationId);

    /** 아이디 묶음 중 그 작성자 유형인 메시지를 한 번에 읽는다(in 절 — 루프 단건 조회 대신). 없는 아이디는 결과에서 빠지고 순서는 정하지 않는다. */
    List<Message> findByIdsAndAuthorType(Collection<Long> ids, MessageAuthorType authorType);

    /**
     * 한 대화에서 그 작성자 유형인 메시지 중 순번 {@code (afterSeq, lastSeq]} 를 순번 오름차순으로 최대 {@code limit} 건 읽는다 — 저장 시각을 함께 돌려준다.
     * 어드민 AI 답변 읽기(#472) 전용이며, 대화 이력을 독자별로 읽는 {@link #findByConversationIdAndSequenceRange} 와 섞지 않는다.
     */
    List<MessageQueryResult> findByConversationIdAndAuthorTypeInSequenceRange(long conversationId, MessageAuthorType authorType, long afterSeq, long lastSeq,
                                                                             int limit);

    /** 고객 · 상담원 메시지에 더해 {@code audience} 가 볼 수 있는 공개 AI 답변을 순번 오름차순으로 읽는다. */
    List<Message> findByConversationIdAndSequenceRange(long conversationId, long afterSeq, long lastSeq, MessageAudience audience, int limit);
    Message insertAndFlush(Message message);
}
