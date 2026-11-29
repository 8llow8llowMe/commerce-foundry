package com.commercefoundry.domainlayer.payment.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.application.command.OrderExpiredCommand;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException;
import com.commercefoundry.domainlayer.payment.application.exception.PaymentPersistenceConflictException.Kind;
import com.commercefoundry.domainlayer.payment.application.port.in.OrderExpiredEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderExpiredEventListenerTest {

    static final String PRIVATE = "PRIVATE_INPUT_SENTINEL";
    static final String ORDER = Long.toString(Long.MAX_VALUE);
    final EventEnvelopeCodec codec = new EventEnvelopeCodec(65536);
    final TopicNames topics = new TopicNames("test", "payment");
    final OrderExpiredEventUseCase useCase = mock(OrderExpiredEventUseCase.class);
    final OrderExpiredEventListener listener = new OrderExpiredEventListener(codec, useCase, topics);
    final UUID event = UUID.randomUUID();

    Map<String, Object> payload() {
        return new LinkedHashMap<>(Map.of("orderId", ORDER, "reservationId", "77", "reason", "PAYMENT_TIMEOUT"));
    }

    String json(String eventType, String producer, Object payload) {
        return codec.encode(new EventEnvelope(event, eventType, 1, Instant.now(), producer, "order", ORDER, codec.toTree(payload)));
    }

    ConsumerRecord<String, String> record(Object payload) {
        return new ConsumerRecord<>(topics.topic("order", "order-expired"), 0, 0, ORDER, json("order-expired", "order", payload));
    }

    void invalid(ConsumerRecord<String, String> record) {
        assertThatThrownBy(() -> listener.onOrderExpired(record)).isInstanceOf(NonRetryableEventException.class)
            .hasMessage("invalid order expired event").hasNoCause();
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("주문 만료 이벤트를 큰 문자열 주문 아이디 그대로 명령으로 바꾼다")
    void mapsToCommand() {
        listener.onOrderExpired(record(payload()));

        verify(useCase).handle(new OrderExpiredCommand(event, Long.MAX_VALUE));
    }

    @ParameterizedTest
    @ValueSource(strings = {"orderId", "reservationId", "reason"})
    @DisplayName("필수 필드가 없거나 숫자면(문자열 계약 우회) 바로 DLT 다")
    void requiredFieldsRejectMissingAndNumeric(String field) {
        Map<String, Object> payload = payload();
        payload.remove(field);
        invalid(record(payload));
        payload.put(field, 42);
        invalid(record(payload));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "01", "-1", " 1", "9223372036854775808", PRIVATE})
    @DisplayName("아이디 형식이 틀리면 원문을 남기지 않고 DLT 다")
    void malformedIdentifiersArePermanent(String id) {
        Map<String, Object> payload = payload();
        payload.put("reservationId", id);
        invalid(record(payload));
    }

    @Test
    @DisplayName("빈 사유는 DLT 다")
    void blankReasonIsPermanent() {
        Map<String, Object> payload = payload();
        payload.put("reason", " ");
        invalid(record(payload));
    }

    @Test
    @DisplayName("키 · 봉투 aggregateId · 페이로드 주문 아이디가 다르면 DLT 다")
    void mismatchedOrderIdIsPermanent() {
        invalid(new ConsumerRecord<>(topics.topic("order", "order-expired"), 0, 0, "1", json("order-expired", "order", payload())));
        Map<String, Object> payload = payload();
        payload.put("orderId", "1");
        invalid(record(payload));
    }

    @Test
    @DisplayName("다른 토픽 · 다른 이벤트 종류 · 다른 생산자의 봉투는 DLT 다")
    void foreignEnvelopeIsPermanent() {
        invalid(new ConsumerRecord<>(topics.topic("order", "order-canceled"), 0, 0, ORDER, json("order-expired", "order", payload())));
        invalid(new ConsumerRecord<>(topics.topic("order", "order-expired"), 0, 0, ORDER, json("order-canceled", "order", payload())));
        invalid(new ConsumerRecord<>(topics.topic("order", "order-expired"), 0, 0, ORDER, json("order-expired", "payment", payload())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "{broken", "{\"eventId\":\"PRIVATE_INPUT_SENTINEL\"}"})
    @DisplayName("읽을 수 없는 봉투는 원문을 남기지 않고 DLT 다")
    void malformedEnvelopeIsPermanent(String value) {
        invalid(new ConsumerRecord<>(topics.topic("order", "order-expired"), 0, 0, ORDER, value));
    }

    @Test
    @DisplayName("저장 충돌 · DB 오류는 재시도 대상으로 올리되 원인 예외와 메시지는 넘기지 않는다")
    void storageFailureIsRetryableWithoutCause() {
        when(useCase.handle(any())).thenThrow(new PaymentPersistenceConflictException(Kind.VERSION, 1L, Long.MAX_VALUE));

        assertThatThrownBy(() -> listener.onOrderExpired(record(payload())))
            .isInstanceOf(IllegalStateException.class)
            .isNotInstanceOf(NonRetryableEventException.class)
            .hasMessage("payment order expiry unavailable: PaymentPersistenceConflictException")
            .hasNoCause();
    }
}
