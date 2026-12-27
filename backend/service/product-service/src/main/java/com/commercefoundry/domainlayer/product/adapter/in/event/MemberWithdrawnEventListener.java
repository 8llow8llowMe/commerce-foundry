package com.commercefoundry.domainlayer.product.adapter.in.event;

import com.commercefoundry.domainlayer.product.adapter.in.event.dto.MemberWithdrawnMessage;
import com.commercefoundry.domainlayer.product.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.IdempotentEventProcessor;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 고객 탈퇴 → 그 회원의 재입고 알림 신청 삭제 컨슈머 (#1927, {@code stock-alert-guide.md} 탈퇴 회원 신청 정리 절). 그룹 {@code <ns>.product.member-withdrawn}.
 * {@code commerce.messaging.enabled} 와 {@code product.member-withdrawn.consumer.enabled} 가 모두 true 일 때만 등록한다(기본 false).
 *
 * <p>처리 기록(inbox, {@code processed_event})과 신청 삭제를 한 트랜잭션으로 묶는다. 지울 신청이 없어도 정상이다.
 *
 * <p>종류 · 생산자 · aggregateType · 버전 · 회원 아이디가 계약과 다르거나 페이로드 · aggregateId · Kafka 키의 회원이 서로 다르면 다른 회원의 신청을
 * 지우지 않게 바로 DLT 로 보낸다. DB 오류는 재시도 뒤 DLT 다. 예외 메시지 · 로그에는 회원 아이디를 싣지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"commerce.messaging.enabled", "product.member-withdrawn.consumer.enabled"})
public class MemberWithdrawnEventListener {

    /** 컨슈머 그룹 목적 토막 — {@code <ns>.product.member-withdrawn}. */
    public static final String CONSUMER_PURPOSE = "member-withdrawn";

    private final MemberWithdrawnEventUseCase memberWithdrawnEventUseCase;
    private final EventEnvelopeCodec eventEnvelopeCodec;
    private final IdempotentEventProcessor idempotentEventProcessor;
    private final TopicNames topicNames;

    @KafkaListener(
        id = "product-member-withdrawn",
        topics = "#{@topicNames.topic(T(com.commercefoundry.domainlayer.product.adapter.in.event.dto.MemberWithdrawnMessage).PRODUCER_SERVICE, "
            + "T(com.commercefoundry.domainlayer.product.adapter.in.event.dto.MemberWithdrawnMessage).EVENT_TYPE)}",
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.domainlayer.product.adapter.in.event.MemberWithdrawnEventListener).CONSUMER_PURPOSE)}"
    )
    public void onMemberWithdrawn(ConsumerRecord<String, String> record) {
        EventEnvelope envelope = eventEnvelopeCodec.decode(record.value());
        if (!MemberWithdrawnMessage.EVENT_TYPE.equals(envelope.eventType()) || !MemberWithdrawnMessage.PRODUCER_SERVICE.equals(envelope.producer())
            || !MemberWithdrawnMessage.AGGREGATE_TYPE.equals(envelope.aggregateType())) {
            throw new NonRetryableEventException("고객 탈퇴 이벤트가 아닙니다. eventId=" + envelope.eventId());
        }
        eventEnvelopeCodec.requireVersion(envelope, MemberWithdrawnMessage.SCHEMA_VERSION);
        long memberId = memberIdOf(envelope, record.key());

        AtomicInteger deleted = new AtomicInteger();
        boolean processed = idempotentEventProcessor.process(topicNames.consumerGroup(CONSUMER_PURPOSE), envelope,
            () -> deleted.set(memberWithdrawnEventUseCase.deleteRestockAlerts(memberId)));
        if (processed) {
            log.info("restock alert subscriptions deleted for withdrawn member. eventId={}, count={}", envelope.eventId(), deleted.get());
        }
    }

    /** 페이로드 · aggregateId · Kafka 키가 모두 같은 회원을 가리킬 때만 아이디를 돌려준다. */
    private long memberIdOf(EventEnvelope envelope, String key) {
        MemberWithdrawnMessage message = eventEnvelopeCodec.payload(envelope, MemberWithdrawnMessage.class);
        if (message == null || message.memberId() == null) {
            // "payload": null 은 봉투 검사를 지나 null 로 읽힌다
            throw new NonRetryableEventException("회원 아이디가 없는 고객 탈퇴 이벤트입니다. eventId=" + envelope.eventId());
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
