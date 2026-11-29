package com.commercefoundry.domainlayer.notification.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.notification.application.command.ConversationHandoffAlertCommand;
import com.commercefoundry.domainlayer.notification.application.port.in.ConversationHandoffAlertUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** support {@code conversation-handoff-requested} v1 계약 (#471-B). */
class ConversationHandoffEventListenerTest {

    private static final String REQUESTED_AT = "2026-11-29T03:00:00Z";
    private final EventEnvelopeCodec codec = new EventEnvelopeCodec(65536);
    private final ConversationHandoffAlertUseCase useCase = mock(ConversationHandoffAlertUseCase.class);
    private final ConversationHandoffEventListener listener = new ConversationHandoffEventListener(useCase, codec);

    @Test
    @DisplayName("v1 계약 — 대화 아이디 · 이관 회차 아이디(문자열) · 요청 시각으로 알림을 요청한다")
    void acceptsV1Contract() {
        listener.onHandoff(value(1, "1001", "2002"));
        verify(useCase).receive(new ConversationHandoffAlertCommand(1001L, 2002L, Instant.parse(REQUESTED_AT)));
        assertThat(ConversationHandoffEventListener.CONSUMER_PURPOSE).isEqualTo("conversation-handoff");
    }

    @ParameterizedTest
    @CsvSource({"PRIVATE_SENTINEL, 2002", "1001, PRIVATE_SENTINEL", "0, 2002", "1001, -1"})
    @DisplayName("아이디 형식 오류는 바로 DLT 이고, 예외 메시지에 값을 싣지 않는다")
    void rejectsInvalidIdsWithoutLeakingValues(String conversationId, String handoffId) {
        assertThatThrownBy(() -> listener.onHandoff(value(1, conversationId, handoffId)))
            .isInstanceOf(NonRetryableEventException.class).hasMessageNotContaining("PRIVATE_SENTINEL").hasNoCause();
        verifyNoInteractions(useCase);
    }

    @Test
    @DisplayName("모르는 새 버전 · 페이로드 null 은 바로 DLT 다")
    void rejectsUnknownVersionAndNullPayload() {
        assertThatThrownBy(() -> listener.onHandoff(value(2, "1001", "2002"))).isInstanceOf(RuntimeException.class);
        String nullPayload = codec.encode(new EventEnvelope(UUID.randomUUID(), "conversation-handoff-requested", 1, Instant.now(), "support",
            "conversation", "1001", tools.jackson.databind.node.NullNode.getInstance()));
        assertThatThrownBy(() -> listener.onHandoff(nullPayload)).isInstanceOf(RuntimeException.class);
        verifyNoInteractions(useCase);
    }

    private String value(int version, String conversationId, String handoffId) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("conversationId", conversationId);
        payload.put("handoffId", handoffId);
        payload.put("reason", "CUSTOMER_REQUEST");
        payload.put("requestedBy", "CUSTOMER");
        payload.put("requestedAt", REQUESTED_AT);
        return codec.encode(new EventEnvelope(UUID.randomUUID(), "conversation-handoff-requested", version, Instant.now(), "support", "conversation",
            conversationId, codec.toTree(payload)));
    }
}
