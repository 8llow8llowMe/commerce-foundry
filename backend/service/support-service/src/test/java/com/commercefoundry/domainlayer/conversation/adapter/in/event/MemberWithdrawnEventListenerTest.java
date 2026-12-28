package com.commercefoundry.domainlayer.conversation.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.conversation.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.EventEnvelopeException;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 고객 탈퇴 이벤트 리스너 — auth 가 내는 JSON 해석, 계약 · 회원 대조, 예외 · 로그에 원문과 회원 아이디가 없는지. 실제 Kafka · DB 흐름은 {@code MemberWithdrawnFlowTest} 다. */
@ExtendWith(OutputCaptureExtension.class)
class MemberWithdrawnEventListenerTest {

    private static final String MEMBER = "1840000000000000001";
    private static final String FORGED = "forged-envelope-value";

    private final MemberWithdrawnEventUseCase useCase = mock(MemberWithdrawnEventUseCase.class);
    private final MemberWithdrawnEventListener listener = new MemberWithdrawnEventListener(useCase, new EventEnvelopeCodec(65_536));
    private final UUID eventId = UUID.randomUUID();

    @Test
    @DisplayName("auth 의 v1 JSON 을 받아 그 회원을 넘긴다. 처리 기록이 없어 다시 온 이벤트도 다시 넘긴다")
    void passesTheMemberEveryTime() {
        var record = record(MEMBER, MEMBER, payload(MEMBER));

        listener.onMemberWithdrawn(record);
        listener.onMemberWithdrawn(record);

        verify(useCase, times(2)).closeConversation(new MemberWithdrawnCommand(eventId, Long.parseLong(MEMBER)));
    }

    @ParameterizedTest
    @CsvSource({FORGED + ",auth,member", "member-withdrawn," + FORGED + ",member", "member-withdrawn,auth," + FORGED})
    @DisplayName("종류 · 생산자 · aggregateType 이 다르면 바로 DLT 다 — 버전이 함께 달라도 봉투 값을 예외에 싣지 않는다")
    void otherEvents(String eventType, String producer, String aggregateType, CapturedOutput output) {
        for (int version : new int[]{1, 2}) {
            assertRejected(new ConsumerRecord<>("topic", 0, 0, MEMBER, envelope(eventType, version, producer, aggregateType, MEMBER, payload(MEMBER))),
                "고객 탈퇴 이벤트가 아닙니다. eventId=" + eventId, output);
        }
    }

    @Test
    @DisplayName("모르는 버전은 재시도 없는 봉투 예외다")
    void unknownVersion(CapturedOutput output) {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(
            new ConsumerRecord<>("topic", 0, 0, MEMBER, envelope("member-withdrawn", 2, "auth", "member", MEMBER, payload(MEMBER)))))
            .isInstanceOf(EventEnvelopeException.class).hasMessageNotContaining(MEMBER);
        assertNothingDone(output);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "null", "{}", "{\"memberId\":null,\"withdrawnAt\":\"2026-12-01T04:00:00Z\"}", "{\"memberId\":\"" + MEMBER + "\"}",
        "{\"memberId\":\"" + MEMBER + "\",\"withdrawnAt\":null}"
    })
    @DisplayName("페이로드 · 회원 아이디 · 탈퇴 시각이 없으면 NPE(재시도)가 아니라 바로 DLT 다")
    void missingPayloadValue(String payload, CapturedOutput output) {
        assertRejected(record(MEMBER, MEMBER, payload), "회원 아이디나 탈퇴 시각이 없는 고객 탈퇴 이벤트입니다. eventId=" + eventId, output);
    }

    @Test
    @DisplayName("Kafka 키 · aggregateId · 페이로드의 회원이 하나라도 다르거나 키가 없으면 닫지 않는다")
    void mismatchedMember(CapturedOutput output) {
        String message = "회원 아이디가 서로 다른 고객 탈퇴 이벤트입니다. eventId=" + eventId;
        assertRejected(record("2", MEMBER, payload(MEMBER)), message, output);
        assertRejected(record(null, MEMBER, payload(MEMBER)), message, output);
        assertRejected(record(MEMBER, "2", payload(MEMBER)), message, output);
        assertRejected(record(MEMBER, MEMBER, payload("2")), message, output);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "0", "-1", "+1", "01", "1.5", " 1", "9999999999999999999", "18400000000000000010"})
    @DisplayName("세 값이 같아도 양의 long 문자열이 아니면 바로 DLT 다 — 예외에 값도 원인도 싣지 않는다")
    void malformedMemberId(String memberId, CapturedOutput output) {
        assertRejected(record(memberId, memberId, payload(memberId)), "회원 아이디 형식이 아닌 고객 탈퇴 이벤트입니다. eventId=" + eventId, output);
    }

    @Test
    @DisplayName("본문이 JSON null 이면 바로 DLT 이고, 빈 레코드 · 읽을 수 없는 본문은 재시도 없는 봉투 예외다")
    void unreadableValue(CapturedOutput output) {
        assertRejected(new ConsumerRecord<>("topic", 0, 0, MEMBER, "null"), "고객 탈퇴 이벤트 봉투가 비었습니다.", output);
        for (String value : new String[]{null, "not-json " + FORGED}) {
            assertThatThrownBy(() -> listener.onMemberWithdrawn(new ConsumerRecord<>("topic", 0, 0, MEMBER, value)))
                .isInstanceOf(EventEnvelopeException.class).hasMessageNotContainingAny(MEMBER, FORGED);
        }
        assertNothingDone(output);
    }

    @Test
    @DisplayName("종료 실패는 그대로 올려 컨슈머가 다시 시도하게 한다")
    void closeFailurePropagates() {
        doThrow(new ConversationException(ConversationErrorCode.LOCK_UNAVAILABLE)).when(useCase).closeConversation(any());

        assertThatThrownBy(() -> listener.onMemberWithdrawn(record(MEMBER, MEMBER, payload(MEMBER)))).isInstanceOf(ConversationException.class);
    }

    private void assertRejected(ConsumerRecord<String, String> record, String message, CapturedOutput output) {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record)).isExactlyInstanceOf(NonRetryableEventException.class).hasNoCause().hasMessage(message);
        assertNothingDone(output);
    }

    private void assertNothingDone(CapturedOutput output) {
        verifyNoInteractions(useCase);
        assertThat(output.getAll()).doesNotContain(MEMBER, FORGED);
    }

    /** auth-service {@code MemberWithdrawnMessage} v1 의 모양 그대로다. */
    private static String payload(String memberId) {
        return "{\"memberId\":\"" + memberId + "\",\"withdrawnAt\":\"2026-12-01T04:00:00Z\"}";
    }

    private ConsumerRecord<String, String> record(String key, String aggregateId, String payload) {
        return new ConsumerRecord<>("topic", 0, 0, key, envelope("member-withdrawn", 1, "auth", "member", aggregateId, payload));
    }

    private String envelope(String eventType, int version, String producer, String aggregateType, String aggregateId, String payload) {
        return "{\"eventId\":\"" + eventId + "\",\"eventType\":\"" + eventType + "\",\"schemaVersion\":" + version
            + ",\"occurredAt\":\"2026-12-01T04:00:00Z\",\"producer\":\"" + producer + "\",\"aggregateType\":\"" + aggregateType + "\",\"aggregateId\":\""
            + aggregateId + "\",\"payload\":" + payload + "}";
    }
}
