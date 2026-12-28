package com.commercefoundry.domainlayer.conversation.adapter.in.event;

import com.commercefoundry.domainlayer.conversation.adapter.in.event.dto.MemberWithdrawnMessage;
import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.conversation.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 고객 탈퇴 → 그 회원의 열린 상담 종료 컨슈머(#1932, {@code support-conversation-guide.md} 회원 탈퇴 종료 절). 그룹 {@code <ns>.support.member-withdrawn}.
 * {@code commerce.messaging.enabled} 와 {@code support.member-withdrawn.consumer.enabled} 가 모두 true 일 때만 등록한다(기본 false).
 *
 * <p>"열린 상담이 있으면 닫는다" 는 상태 조건으로 멱등이라 처리 기록(inbox)을 두지 않는다. 다시 온 이벤트는 닫을 것이 없어 그대로 성공한다.
 *
 * <p>종류 · 생산자 · aggregateType · 버전 · 탈퇴 시각이 계약과 다르거나 페이로드 · aggregateId · Kafka 키의 회원이 서로 다르면 다른 회원의 상담을 닫지 않게
 * 바로 DLT 로 보낸다. 예외 메시지 · 로그에는 원문과 회원 아이디를 싣지 않는다.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"commerce.messaging.enabled", "support.member-withdrawn.consumer.enabled"})
public class MemberWithdrawnEventListener {

    /** 컨슈머 그룹 목적 토막 — {@code <ns>.support.member-withdrawn}. */
    public static final String CONSUMER_PURPOSE = "member-withdrawn";

    private final MemberWithdrawnEventUseCase memberWithdrawnEventUseCase;
    private final EventEnvelopeCodec eventEnvelopeCodec;

    @KafkaListener(
        id = "support-member-withdrawn",
        topics = "#{@topicNames.topic(T(com.commercefoundry.domainlayer.conversation.adapter.in.event.dto.MemberWithdrawnMessage).PRODUCER_SERVICE, "
            + "T(com.commercefoundry.domainlayer.conversation.adapter.in.event.dto.MemberWithdrawnMessage).EVENT_TYPE)}",
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.domainlayer.conversation.adapter.in.event.MemberWithdrawnEventListener).CONSUMER_PURPOSE)}"
    )
    public void onMemberWithdrawn(ConsumerRecord<String, String> record) {
        EventEnvelope envelope = eventEnvelopeCodec.decode(record.value());
        if (envelope == null) {
            // 본문이 JSON null 이면 코덱이 예외 없이 null 을 준다
            throw new NonRetryableEventException("고객 탈퇴 이벤트 봉투가 비었습니다.");
        }
        // 종류를 버전보다 먼저 본다 — 버전 예외의 메시지에는 봉투의 종류 값이 그대로 실린다
        if (!MemberWithdrawnMessage.EVENT_TYPE.equals(envelope.eventType()) || !MemberWithdrawnMessage.PRODUCER_SERVICE.equals(envelope.producer())
            || !MemberWithdrawnMessage.AGGREGATE_TYPE.equals(envelope.aggregateType())) {
            throw new NonRetryableEventException("고객 탈퇴 이벤트가 아닙니다. eventId=" + envelope.eventId());
        }
        eventEnvelopeCodec.requireVersion(envelope, MemberWithdrawnMessage.SCHEMA_VERSION);
        memberWithdrawnEventUseCase.closeConversation(new MemberWithdrawnCommand(envelope.eventId(), memberIdOf(envelope, record.key())));
    }

    /** 페이로드 · aggregateId · Kafka 키가 모두 같은 회원을 가리킬 때만 아이디를 돌려준다. */
    private long memberIdOf(EventEnvelope envelope, String key) {
        MemberWithdrawnMessage message = eventEnvelopeCodec.payload(envelope, MemberWithdrawnMessage.class);
        if (message == null || message.memberId() == null || message.withdrawnAt() == null) {
            // "payload": null 은 봉투 검사를 지나 null 로 읽힌다
            throw new NonRetryableEventException("회원 아이디나 탈퇴 시각이 없는 고객 탈퇴 이벤트입니다. eventId=" + envelope.eventId());
        }
        String memberId = message.memberId();
        if (!memberId.equals(envelope.aggregateId()) || !memberId.equals(key)) {
            throw new NonRetryableEventException("회원 아이디가 서로 다른 고객 탈퇴 이벤트입니다. eventId=" + envelope.eventId());
        }
        if (memberId.matches("[1-9][0-9]{0,18}")) {
            try {
                return Long.parseLong(memberId);
            } catch (NumberFormatException exception) {
                // long 범위를 넘는 19자리 — 원문이 담긴 예외를 원인으로 남기지 않는다
            }
        }
        throw new NonRetryableEventException("회원 아이디 형식이 아닌 고객 탈퇴 이벤트입니다. eventId=" + envelope.eventId());
    }
}
