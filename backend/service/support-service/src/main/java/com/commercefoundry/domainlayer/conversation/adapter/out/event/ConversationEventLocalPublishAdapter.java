package com.commercefoundry.domainlayer.conversation.adapter.out.event;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamMemberDisconnect;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 같은 인스턴스의 실시간 연결에만 직접 전달한다 (#470 PR-1a) — 스프링 애플리케이션 이벤트로 내보내고 WebSocket 연결 레지스트리가 받는다.
 * 인스턴스 간 전달({@code support.stream.relay.enabled=true})을 켜면 {@code ConversationEventRedisRelayAdapter} 가 대신한다 (#470 PR-1b).
 */
@Component
@ConditionalOnProperty(name = "support.stream.relay.enabled", havingValue = "false", matchIfMissing = true)
@RequiredArgsConstructor
public class ConversationEventLocalPublishAdapter implements ConversationEventPublishPort {

    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    public void publish(ConversationStreamEvent event) {
        applicationEventPublisher.publishEvent(event);
    }

    @Override
    public void disconnectMember(long memberId) {
        applicationEventPublisher.publishEvent(new ConversationStreamMemberDisconnect(memberId));
    }
}
