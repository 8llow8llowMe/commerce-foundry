package com.commercefoundry.domainlayer.payment.adapter.in.event;

import com.commercefoundry.domainlayer.payment.application.command.OrderExpiredCommand;
import com.commercefoundry.domainlayer.payment.application.port.in.OrderExpiredEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * order 의 주문 만료 이벤트({@code <ns>.order.order-expired}) 컨슈머 (#892, {@code payment-guide.md} §5-1). 그룹은 {@code <ns>.payment.order-expiry} 로
 * product-service 의 선점 해제 컨슈머와 따로 받는다.
 *
 * <p>이벤트는 알림이다 — 결제 쪽은 주문 아이디로 활성 결제 시도를 다시 읽어 결제키 없는 READY 만 버린다. 상태가 정본이라 inbox 를 두지 않는다: 같은 이벤트를 다시 받으면
 * 이미 버린 시도는 활성 시도가 아니어서 아무것도 하지 않는다. 봉투 · 페이로드가 계약과 다르면 다시 받아도 같아 바로 DLT 다. 저장 충돌 · DB 오류는 공용 컨테이너가
 * 재시도한 뒤 DLT 다. 원문 · 원인 예외는 Kafka 오류 처리기에 넘기지 않는다.
 *
 * <p>{@code commerce.messaging.enabled} 와 {@code payment.order-expiry.consumer.enabled} 가 모두 true 일 때만 등록한다(기본 false).
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"commerce.messaging.enabled", "payment.order-expiry.consumer.enabled"}, havingValue = "true")
public class OrderExpiredEventListener {

    /** 컨슈머 그룹 목적 토막 — {@code <ns>.payment.order-expiry}. */
    public static final String CONSUMER_PURPOSE = "order-expiry";
    static final String EVENT_TYPE = "order-expired";

    private static final JsonMapper WIRE_MAPPER = JsonMapper.builder().build();
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private final EventEnvelopeCodec eventEnvelopeCodec;
    private final OrderExpiredEventUseCase orderExpiredEventUseCase;
    private final TopicNames topicNames;

    @KafkaListener(id = "payment-order-expiry",
        topics = "#{@topicNames.topic('order', 'order-expired')}",
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.domainlayer.payment.adapter.in.event.OrderExpiredEventListener).CONSUMER_PURPOSE)}")
    public void onOrderExpired(ConsumerRecord<String, String> record) {
        OrderExpiredCommand command;
        try {
            JsonNode wire = WIRE_MAPPER.readTree(record.value());
            String eventId = text(wire, "eventId");
            text(wire, "aggregateId"); // Jackson 의 숫자→문자열 변환으로 wire 계약을 우회하지 못하게 한다
            if (!eventId.matches(UUID_PATTERN) || wire.get("schemaVersion") == null || !wire.get("schemaVersion").isIntegralNumber()) {
                throw new IllegalArgumentException();
            }
            EventEnvelope envelope = eventEnvelopeCodec.decode(record.value());
            if (envelope == null || !EVENT_TYPE.equals(envelope.eventType()) || !topicNames.topic("order", EVENT_TYPE).equals(record.topic())
                || !"order".equals(envelope.producer()) || !"order".equals(envelope.aggregateType()) || envelope.schemaVersion() != 1) {
                throw new IllegalArgumentException();
            }
            JsonNode payload = envelope.payload();
            String orderId = text(payload, "orderId");
            if (!orderId.equals(envelope.aggregateId()) || !orderId.equals(record.key())) {
                throw new IllegalArgumentException();
            }
            id(text(payload, "reservationId"));
            if (text(payload, "reason").isBlank()) { // order 소유 코드(PAYMENT_TIMEOUT) — 값은 읽지 않고 모양만 본다
                throw new IllegalArgumentException();
            }
            command = new OrderExpiredCommand(envelope.eventId(), id(orderId));
        } catch (RuntimeException failure) {
            // 역직렬화 · 입력 예외의 원문 · 타입 · 원인을 Kafka 오류 처리기에 넘기지 않는다
            throw new NonRetryableEventException("invalid order expired event");
        }
        try {
            orderExpiredEventUseCase.handle(command);
        } catch (RuntimeException failure) {
            // 저장 충돌 · DB 오류는 재시도로 풀린다. 원인 메시지(행 값을 담을 수 있다)는 버리고 예외 종류만 남긴다
            throw new IllegalStateException("payment order expiry unavailable: " + failure.getClass().getSimpleName());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            throw new IllegalArgumentException();
        }
        return value.asString();
    }

    private static long id(String value) {
        if (!value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException();
        }
        return Long.parseLong(value);
    }
}
