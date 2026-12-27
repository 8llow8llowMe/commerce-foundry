package com.commercefoundry.domainlayer.product.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.product.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.IdempotentEventProcessor;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.EventEnvelopeException;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.support.InMemoryProcessedEventStore;
import com.commercefoundry.messaging.support.NoOpTransactionManager;
import java.time.Clock;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.support.TransactionTemplate;

/** 고객 탈퇴 이벤트 리스너 — auth 가 내는 JSON 해석, 회원 아이디 대조, 로그 · 예외에 회원 아이디가 없는지. 실제 Kafka · DB 흐름은 {@code MemberWithdrawnFlowTest} 다. */
@ExtendWith(OutputCaptureExtension.class)
class MemberWithdrawnEventListenerTest {

    private static final String MEMBER = "1840000000000000001";

    private final MemberWithdrawnEventUseCase useCase = mock(MemberWithdrawnEventUseCase.class);
    private final InMemoryProcessedEventStore processedEventStore = new InMemoryProcessedEventStore();
    private final MemberWithdrawnEventListener listener = new MemberWithdrawnEventListener(useCase, new EventEnvelopeCodec(65_536),
        new IdempotentEventProcessor(() -> processedEventStore, new TransactionTemplate(new NoOpTransactionManager()), Clock.systemUTC()),
        new TopicNames("commerce-foundry.test", "product"));

    @Test
    @DisplayName("auth 의 v1 JSON 을 받아 그 회원의 신청을 한 번만 지우고, 로그에는 eventId 와 건수만 남긴다")
    void deletesOnce(CapturedOutput output) {
        given(useCase.deleteRestockAlerts(Long.parseLong(MEMBER))).willReturn(2);
        UUID eventId = UUID.randomUUID();
        ConsumerRecord<String, String> record = record(MEMBER, eventId, MEMBER, payload(MEMBER));

        listener.onMemberWithdrawn(record);
        listener.onMemberWithdrawn(record);

        verify(useCase).deleteRestockAlerts(Long.parseLong(MEMBER));
        verifyNoMoreInteractions(useCase);
        assertThat(processedEventStore.size()).isEqualTo(1);
        assertThat(output).contains("eventId=" + eventId + ", count=2").doesNotContain(MEMBER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "", "0", "-1", "+1", "01", "1.5", " 1", "9999999999999999999"})
    @DisplayName("세 값이 같아도 양의 long 문자열이 아니면 재시도 없는 예외(DLT)다 — 예외에 값도 원인도 싣지 않는다")
    void malformedMemberId(String memberId) {
        UUID eventId = UUID.randomUUID();

        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(memberId, eventId, memberId, payload(memberId))))
            .isInstanceOf(NonRetryableEventException.class).hasNoCause()
            .hasMessage("회원 아이디 형식이 아닌 고객 탈퇴 이벤트입니다. eventId=" + eventId);
        assertNothingDone();
    }

    @Test
    @DisplayName("Kafka 키나 aggregateId 가 페이로드의 회원과 다르거나 키가 없으면 지우지 않는다 — 예외에 회원 아이디를 싣지 않는다")
    void mismatchedMember() {
        UUID eventId = UUID.randomUUID();
        String message = "회원 아이디가 서로 다른 고객 탈퇴 이벤트입니다. eventId=" + eventId;

        assertThatThrownBy(() -> listener.onMemberWithdrawn(record("2", eventId, MEMBER, payload(MEMBER))))
            .isInstanceOf(NonRetryableEventException.class).hasMessage(message);
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(null, eventId, MEMBER, payload(MEMBER))))
            .isInstanceOf(NonRetryableEventException.class).hasMessage(message);
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(MEMBER, eventId, "2", payload(MEMBER))))
            .isInstanceOf(NonRetryableEventException.class).hasMessage(message);
        assertNothingDone();
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "{\"memberId\":null}"})
    @DisplayName("페이로드나 회원 아이디가 없으면 NPE(재시도)가 아니라 재시도 없는 예외(DLT)다")
    void missingMemberId(String payload) {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(MEMBER, UUID.randomUUID(), MEMBER, payload)))
            .isInstanceOf(NonRetryableEventException.class);
        assertNothingDone();
    }

    @Test
    @DisplayName("빈 레코드 · 읽을 수 없는 본문은 봉투 예외(재시도 없음)다")
    void unreadableValue() {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(new ConsumerRecord<>("topic", 0, 0, MEMBER, null))).isInstanceOf(EventEnvelopeException.class);
        assertThatThrownBy(() -> listener.onMemberWithdrawn(new ConsumerRecord<>("topic", 0, 0, MEMBER, "not-json"))).isInstanceOf(EventEnvelopeException.class);
        assertNothingDone();
    }

    @Test
    @DisplayName("DB 오류는 그대로 올려 재시도하게 하고 처리 기록은 롤백한다")
    void databaseErrorPropagates() {
        given(useCase.deleteRestockAlerts(Long.parseLong(MEMBER))).willThrow(new QueryTimeoutException("timeout"));

        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(MEMBER, UUID.randomUUID(), MEMBER, payload(MEMBER))))
            .isInstanceOf(QueryTimeoutException.class);
        assertThat(processedEventStore.size()).isZero();
    }

    private void assertNothingDone() {
        verifyNoInteractions(useCase);
        assertThat(processedEventStore.size()).isZero();
    }

    /** auth-service {@code MemberWithdrawnMessage} v1 의 모양 그대로다. */
    private static String payload(String memberId) {
        return "{\"memberId\":\"" + memberId + "\",\"withdrawnAt\":\"2026-12-01T04:00:00Z\"}";
    }

    private static ConsumerRecord<String, String> record(String key, UUID eventId, String aggregateId, String payload) {
        return new ConsumerRecord<>("topic", 0, 0, key, "{\"eventId\":\"" + eventId + "\",\"eventType\":\"member-withdrawn\",\"schemaVersion\":1,"
            + "\"occurredAt\":\"2026-12-01T04:00:00Z\",\"producer\":\"auth\",\"aggregateType\":\"member\",\"aggregateId\":\"" + aggregateId
            + "\",\"payload\":" + payload + "}");
    }
}
