package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionCutoffs;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionSubject;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 상담 본문 보존 정리(#470). 빈 아이디 목록은 질의하지 않고 빈 결과를 돌려준다. */
public interface ConversationRetentionStorePort {

    /** 커서보다 뒤인 만료 후보를 아이디 순으로. 보류한 대화는 빠진다. 본문을 보지 않은 판정이라 3년 보존 대화가 섞일 수 있다. */
    List<Long> findCandidateIds(ConversationRetentionCutoffs cutoffs, long afterConversationId, int limit);

    List<ConversationRetentionSubject> findSubjects(Collection<Long> conversationIds);

    /** 대화 행을 잠근 뒤 새로 읽은 사실. 다른 트랜잭션이 잠근 대화는 기다리지 않고 결과에서 빠진다. */
    List<ConversationRetentionSubject> lockSubjects(Collection<Long> conversationIds);

    /** 고객 메시지 본문. 고객 메시지가 없는 대화는 결과에 없다. */
    Map<Long, List<String>> findCustomerContents(Collection<Long> conversationIds);

    /** 종료되고 보류가 없는 대화의 아직 지우지 않은 본문을 그 언어의 고정 문구로 덮고, 바꾼 메시지 수를 돌려준다. */
    int eraseContents(Collection<Long> conversationIds, ConversationLocale locale, Instant erasedAt);

    long countUndated();
}
