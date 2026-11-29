package com.commercefoundry.domainlayer.campaign.adapter.in.event;

import com.commercefoundry.domainlayer.campaign.adapter.in.event.dto.MarketingTriggerMessage;
import com.commercefoundry.domainlayer.campaign.application.command.MarketingTriggerCommand;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingTriggerUseCase;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.properties.MessagingProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 마케팅 시나리오 트리거 컨슈머 (#230 PR-C1). 그룹 {@code <ns>.operations.marketing-trigger} 하나가 order · product 의 트리거 토픽을 받는다.
 * <b>기본 OFF</b> — {@code operations.marketing-delivery.enabled}(env {@code MARKETING_DELIVERY_ENABLED}) 와 메시징이 모두 켜져 있을 때만 빈을 만든다.
 *
 * <p>처리 기록(inbox)을 두지 않는다 — 같은 시나리오 · 회원 · 대상이 발송 예약의 유니크 키라 같은 이벤트가 다시 와도 예약은 한 건이다.
 * 읽을 수 없는 봉투 · 모르는 새 버전 · 모르는 시나리오 · 아이디 · 대상 키 형식 오류는 다시 받아도 같아 바로 DLT 다. 수신 동의 조회 실패 · DB 오류는
 * 재시도 뒤 DLT 다({@code commerce.messaging.retry.*}). 예외 메시지에 회원 아이디 · 대상 키를 싣지 않는다(이벤트 아이디만).
 */
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"operations.marketing-delivery.enabled", MessagingProperties.ENABLED})
public class MarketingTriggerEventListener {

    /** 컨슈머 그룹 목적 토막 — {@code <ns>.operations.marketing-trigger}. */
    public static final String CONSUMER_PURPOSE = "marketing-trigger";

    private final MarketingTriggerUseCase marketingTriggerUseCase;
    private final EventEnvelopeCodec eventEnvelopeCodec;

    @KafkaListener(
        id = "marketing-trigger",
        topics = {
            "#{@topicNames.topic(T(com.commercefoundry.domainlayer.campaign.adapter.in.event.dto.MarketingTriggerMessage).PRODUCER_ORDER, "
                + "T(com.commercefoundry.domainlayer.campaign.adapter.in.event.dto.MarketingTriggerMessage).EVENT_TYPE)}",
            "#{@topicNames.topic(T(com.commercefoundry.domainlayer.campaign.adapter.in.event.dto.MarketingTriggerMessage).PRODUCER_PRODUCT, "
                + "T(com.commercefoundry.domainlayer.campaign.adapter.in.event.dto.MarketingTriggerMessage).EVENT_TYPE)}"
        },
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.domainlayer.campaign.adapter.in.event.MarketingTriggerEventListener).CONSUMER_PURPOSE)}"
    )
    public void onTrigger(String value) {
        marketingTriggerUseCase.receive(commandOf(value));
    }

    MarketingTriggerCommand commandOf(String value) {
        EventEnvelope envelope = eventEnvelopeCodec.decode(value);
        eventEnvelopeCodec.requireVersion(envelope, MarketingTriggerMessage.SCHEMA_VERSION);
        MarketingTriggerMessage message = eventEnvelopeCodec.payload(envelope, MarketingTriggerMessage.class);
        if (message == null) {
            throw new NonRetryableEventException("페이로드가 없는 마케팅 트리거입니다. eventId=" + envelope.eventId());
        }
        try {
            return new MarketingTriggerCommand(MarketingScenario.valueOf(String.valueOf(message.scenario())), Long.parseLong(String.valueOf(message.memberId())),
                message.subjectKey());
        } catch (IllegalArgumentException exception) {
            // NumberFormatException 포함 — 값은 메시지에 싣지 않는다
            throw new NonRetryableEventException("형식이 맞지 않는 마케팅 트리거입니다. eventId=" + envelope.eventId());
        }
    }
}
