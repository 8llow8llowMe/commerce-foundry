package com.commercefoundry.domainlayer.cart.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.cart.application.command.MemberWithdrawnCommand;
import com.commercefoundry.domainlayer.cart.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import com.commercefoundry.messaging.event.EventEnvelope;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.EventEnvelopeException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 회원 탈퇴 이벤트 v1 해석 (#1926). */
class MemberWithdrawnEventListenerTest {

    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-4000-8000-000000000009");
    private static final Map<String, Object> PAYLOAD = Map.of("memberId", "30", "withdrawnAt", "2026-12-26T00:00:00Z");

    private final EventEnvelopeCodec codec = new EventEnvelopeCodec(65536);
    private final MemberWithdrawnEventUseCase useCase = mock(MemberWithdrawnEventUseCase.class);
    private final MemberWithdrawnEventListener listener = new MemberWithdrawnEventListener(codec, useCase);

    @Test
    void acceptsActualV1Contract() {
        listener.onMemberWithdrawn(record("30", "member-withdrawn", 1, "auth", "member", "30", PAYLOAD));

        verify(useCase).clearCart(new MemberWithdrawnCommand(EVENT_ID, 30L));
    }

    @Test
    void jsonLiteralNullIsImmediatelyNonRetryable() {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(new ConsumerRecord<>("topic", 0, 0, "30", "null")))
            .isInstanceOf(NonRetryableEventException.class).hasNoCause();
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @CsvSource({"member-joined,1,auth,member", "member-withdrawn,1,order,member", "member-withdrawn,1,auth,order"})
    void rejectsForeignEnvelope(String eventType, int version, String producer, String aggregateType) {
        assertNonRetryable(record("30", eventType, version, producer, aggregateType, "30", PAYLOAD));
    }

    /** 코덱 예외도 공용 오류 처리기가 재시도하지 않는 예외다. */
    @Test
    void rejectsUnsupportedVersion() {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record("30", "member-withdrawn", 2, "auth", "member", "30", PAYLOAD)))
            .isInstanceOf(EventEnvelopeException.class);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "9223372036854775808", "PRIVATE_SENTINEL"})
    void rejectsInvalidIdWithoutLeakingIt(String id) {
        assertNonRetryable(record(id, "member-withdrawn", 1, "auth", "member", id, Map.of("memberId", id, "withdrawnAt", "2026-12-26T00:00:00Z")));
    }

    /** 키 · 봉투 · 본문의 회원이 다르면 어느 회원의 장바구니를 지울지 확정할 수 없다. */
    @Test
    void rejectsMismatchedMemberAndMissingFields() {
        assertNonRetryable(record("31", "member-withdrawn", 1, "auth", "member", "30", PAYLOAD));
        assertNonRetryable(record("31", "member-withdrawn", 1, "auth", "member", "31", PAYLOAD));
        assertNonRetryable(record("30", "member-withdrawn", 1, "auth", "member", "30", Map.of("memberId", "30")));
        assertNonRetryable(record("30", "member-withdrawn", 1, "auth", "member", "30", Map.of("withdrawnAt", "2026-12-26T00:00:00Z")));
    }

    private void assertNonRetryable(ConsumerRecord<String, String> record) {
        assertThatThrownBy(() -> listener.onMemberWithdrawn(record)).isInstanceOf(NonRetryableEventException.class)
            .hasMessageNotContaining("PRIVATE_SENTINEL");
        verifyNoInteractions(useCase);
    }

    private ConsumerRecord<String, String> record(String key, String eventType, int version, String producer, String aggregateType,
                                                  String aggregateId, Map<String, Object> payload) {
        var envelope = new EventEnvelope(EVENT_ID, eventType, version, Instant.parse("2026-12-26T00:00:00Z"), producer, aggregateType, aggregateId,
            codec.toTree(payload));
        return new ConsumerRecord<>("commerce-foundry.test.auth.member-withdrawn", 0, 0, key, codec.encode(envelope));
    }
}
