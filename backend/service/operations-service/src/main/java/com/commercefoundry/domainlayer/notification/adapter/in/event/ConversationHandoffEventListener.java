package com.commercefoundry.domainlayer.notification.adapter.in.event;

import com.commercefoundry.domainlayer.notification.adapter.in.event.dto.ConversationHandoffRequestedMessage;
import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.in.ConversationHandoffAlertUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.properties.MessagingProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 상담원 이관 요청 컨슈머 (#471-B2). 그룹 {@code <ns>.operations.conversation-handoff}.
 * <b>기본 OFF</b> — {@code operations.notifications.cs-handoff-alert.enabled}(env {@code OPERATIONS_CS_HANDOFF_ALERT_ENABLED}) 와 메시징이 모두 켜져 있을 때만 빈을 만든다.
 *
 * <p>처리 기록(inbox)을 두지 않는다 — 이관 회차 아이디가 {@code cs_handoff_alert} 의 기본키라 같은 이벤트가 다시 와도 알림은 한 번이다.
 * 새 그룹은 {@code auto.offset.reset=latest} 다 — 켜기 전에 쌓인 이관(최대 보존 7일)을 한꺼번에 알리지 않는다. 대기 건은 어드민 상담 큐에서 본다.
 * 읽을 수 없는 봉투 · 모르는 새 버전 · 아이디 형식 오류는 다시 받아도 같아 바로 DLT 다. 받는 사람 조회 실패 · DB 오류는 재시도 뒤 DLT 다.
 * 예외 메시지에는 이벤트 아이디만 싣는다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"operations.notifications.cs-handoff-alert.enabled", MessagingProperties.ENABLED})
public class ConversationHandoffEventListener {

    /** 컨슈머 그룹 목적 토막 — {@code <ns>.operations.conversation-handoff}. */
    public static final String CONSUMER_PURPOSE = "conversation-handoff";

    private final ConversationHandoffAlertUseCase useCase;
    private final EventEnvelopeCodec eventEnvelopeCodec;

    @KafkaListener(
        id = "conversation-handoff",
        topics = "#{@topicNames.topic(T(com.commercefoundry.domainlayer.notification.adapter.in.event.dto.ConversationHandoffRequestedMessage).PRODUCER, "
            + "T(com.commercefoundry.domainlayer.notification.adapter.in.event.dto.ConversationHandoffRequestedMessage).EVENT_TYPE)}",
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.domainlayer.notification.adapter.in.event.ConversationHandoffEventListener).CONSUMER_PURPOSE)}",
        properties = "auto.offset.reset=latest"
    )
    public void onHandoff(String value) {
        useCase.receive(commandOf(value));
    }

    ConversationHandoffAlertCommand commandOf(String value) {
        EventEnvelope envelope = eventEnvelopeCodec.decode(value);
        eventEnvelopeCodec.requireVersion(envelope, ConversationHandoffRequestedMessage.SCHEMA_VERSION);
        ConversationHandoffRequestedMessage message = eventEnvelopeCodec.payload(envelope, ConversationHandoffRequestedMessage.class);
        if (message == null || message.requestedAt() == null) {
            throw new NonRetryableEventException("페이로드가 없는 상담원 이관 요청입니다. eventId=" + envelope.eventId());
        }
        try {
            return new ConversationHandoffAlertCommand(Long.parseLong(String.valueOf(message.conversationId())), Long.parseLong(String.valueOf(message.handoffId())),
                message.requestedAt());
        } catch (IllegalArgumentException exception) {
            // NumberFormatException 포함 — 값은 메시지에 싣지 않는다
            throw new NonRetryableEventException("형식이 맞지 않는 상담원 이관 요청입니다. eventId=" + envelope.eventId());
        }
    }
}
