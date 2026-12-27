package com.commercefoundry.domainlayer.cart.adapter.in.event;

import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.cart.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** auth-service 의 {@code member-withdrawn} v1 을 받는다 (#1926). 기본 꺼짐. 원문 값은 예외에 싣지 않는다. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"commerce.messaging.enabled", "order.member-withdrawal.consumer.enabled"}, havingValue = "true")
public class MemberWithdrawnEventListener {

    private final EventEnvelopeCodec eventEnvelopeCodec;
    private final MemberWithdrawnEventUseCase memberWithdrawnEventUseCase;

    @KafkaListener(id = "member-withdrawn", topics = "#{@topicNames.topic('auth', 'member-withdrawn')}",
        groupId = "#{@topicNames.consumerGroup('member-withdrawn')}")
    public void onMemberWithdrawn(ConsumerRecord<String, String> record) {
        EventEnvelope envelope = eventEnvelopeCodec.decode(record.value());
        if (envelope == null) {
            throw new NonRetryableEventException("missing member withdrawal envelope");
        }
        eventEnvelopeCodec.requireVersion(envelope, 1);
        if (!"member-withdrawn".equals(envelope.eventType()) || !"auth".equals(envelope.producer()) || !"member".equals(envelope.aggregateType())) {
            throw new NonRetryableEventException("unexpected member withdrawal envelope");
        }
        MemberWithdrawnMessage message = eventEnvelopeCodec.payload(envelope, MemberWithdrawnMessage.class);
        MemberWithdrawnCommand command;
        try {
            if (message == null || message.withdrawnAt() == null || !envelope.aggregateId().equals(message.memberId())
                || !envelope.aggregateId().equals(record.key())) {
                throw new IllegalArgumentException();
            }
            command = new MemberWithdrawnCommand(envelope.eventId(), id(message.memberId()));
        } catch (RuntimeException exception) {
            throw new NonRetryableEventException("invalid member withdrawal payload");
        }
        memberWithdrawnEventUseCase.clearCart(command);
    }

    private static long id(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException();
        }
        return Long.parseLong(value);
    }

    /** 정본은 auth-service 의 {@code MemberWithdrawnMessage} 다. */
    public record MemberWithdrawnMessage(String memberId, Instant withdrawnAt) {
    }
}
