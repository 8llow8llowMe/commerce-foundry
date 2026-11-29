package com.commercefoundry.domainlayer.conversation.adapter.out.event;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationHandoffEventPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationEventKind;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 상담원 이관 요청을 messaging-core {@link EventPublisher} 로 outbox({@code support.outbox})에 넣는다. 메시징이 꺼져 있어도 저장은 하고 릴레이만 멈춘다.
 * 토픽은 {@code <namespace>.support.conversation-handoff-requested}, 키는 대화 아이디다 — 같은 대화의 이관 이벤트가 한 파티션에서 순서대로 간다.
 */
@Component
@RequiredArgsConstructor
public class ConversationHandoffEventAdapter implements ConversationHandoffEventPort {

    private final EventPublisher eventPublisher;

    @Override
    public void handoffRequested(long handoffId, ConversationEvent event) {
        if (event.kind() != ConversationEventKind.HANDOFF_REQUESTED) {
            // 호출 실수다 — 이관 요청이 아닌 전이를 이관 알림으로 내보내지 않는다
            throw new IllegalArgumentException("Only HANDOFF_REQUESTED is published: " + event.kind());
        }
        String conversationId = Long.toString(event.conversationId());
        ConversationHandoffRequestedMessage message = new ConversationHandoffRequestedMessage(conversationId, Long.toString(handoffId),
            event.reason().name(), event.actorType().name(), event.occurredAt());
        eventPublisher.publish(new DomainEvent(ConversationHandoffRequestedMessage.AGGREGATE_TYPE, conversationId,
            ConversationHandoffRequestedMessage.EVENT_TYPE, ConversationHandoffRequestedMessage.SCHEMA_VERSION, message));
    }
}
