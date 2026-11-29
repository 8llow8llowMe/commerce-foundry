package com.commercefoundry.domainlayer.conversation.adapter.out.event;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 같은 인스턴스의 실시간 연결에 직접 전달한다 (#470 PR-1a) — 스프링 애플리케이션 이벤트로 내보내고 WebSocket 연결 레지스트리가 받는다.
 * 다중 인스턴스 전달(Redis pub/sub)은 PR-1b 가 이 어댑터 옆에 더한다.
 */
@Component
@RequiredArgsConstructor
public class ConversationEventLocalPublishAdapter implements ConversationEventPublishPort {

    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    public void publish(ConversationStreamEvent event) {
        applicationEventPublisher.publishEvent(event);
    }
}
