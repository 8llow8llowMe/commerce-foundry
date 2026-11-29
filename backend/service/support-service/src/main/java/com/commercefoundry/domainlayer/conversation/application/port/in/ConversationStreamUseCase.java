package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import java.util.Optional;

/** 상담 실시간 연결 (#470 PR-1a, 설계 3~5). */
public interface ConversationStreamUseCase {

    /** 본인 대화의 1회용 티켓 — 회원은 토큰, 비회원은 비회원 자격으로 소유를 확인한다(남의 대화 · 없는 대화는 SUPPORT 404). */
    ConversationWebResponses.StreamTicket issueTicket(long conversationId, Long memberId, String guestToken);

    /** 연결 때 티켓을 한 번만 소비한다. 형식 · 만료 · 재사용이면 빈 값이다. */
    Optional<ConversationStreamGrant> open(String ticket);

    /** 순번 재구독 — 소유를 다시 확인하고 {@code afterSeq} 다음 메시지를 순서대로 돌려준다. */
    ConversationWebResponses.StreamSnapshot snapshot(ConversationStreamGrant grant, long afterSeq);
}
