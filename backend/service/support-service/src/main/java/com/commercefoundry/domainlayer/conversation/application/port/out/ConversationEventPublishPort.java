package com.commercefoundry.domainlayer.conversation.application.port.out;

import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;

/**
 * 상담 실시간 이벤트 전달 (#470). PR-1a 는 같은 인스턴스의 연결에만 직접 전달한다. 다중 인스턴스 전달(Redis pub/sub {@code support:events:*})은 PR-1b 다.
 * 전달은 최선 노력이다 — DB 가 정본이고 빠진 것은 클라이언트가 순번 재구독(snapshot)으로 채운다.
 */
public interface ConversationEventPublishPort {

    void publish(ConversationStreamEvent event);
}
