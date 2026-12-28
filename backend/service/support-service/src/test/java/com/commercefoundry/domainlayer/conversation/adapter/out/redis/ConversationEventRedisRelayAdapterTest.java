package com.commercefoundry.domainlayer.conversation.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.out.event.ConversationEventLocalPublishAdapter;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamMemberDisconnect;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageAuthorType;
import com.commercefoundry.domainlayer.conversation.domain.model.MessageStatus;
import com.commercefoundry.global.config.SupportStreamRelayConfig;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class ConversationEventRedisRelayAdapterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ConversationStreamEvent CREATED = ConversationStreamEvent.messageCreated(11L, 500L, 4, MessageAuthorType.AGENT,
        MessageStatus.COMPLETED, "전화 010-****-****");
    private static final ConversationStreamEvent STATUS = ConversationStreamEvent.statusChanged(11L, ConversationStatus.RESOLVED, 4);
    private static final ConversationStreamEvent SHIPMENT_ANSWER = ConversationStreamEvent.shipmentAnswerCreated(11L, 501L, 5,
        MessageStatus.COMPLETED, "배송 중입니다.");
    private static final ConversationStreamEvent FAQ_ANSWER = ConversationStreamEvent.faqAnswerCreated(11L, 502L, 6,
        MessageStatus.COMPLETED, "면 소재입니다.");

    private final ApplicationEventPublisher local = mock(ApplicationEventPublisher.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ConversationEventRedisRelayAdapter relay = new ConversationEventRedisRelayAdapter(local, redis, JSON);

    @Test
    void publishDeliversLocallyAndSendsFrameWithOriginToChannel() {
        relay.publish(CREATED);

        verify(local).publishEvent(CREATED);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq("support:events:conversation"), payload.capture());
        var frame = JSON.readTree(payload.getValue());
        assertThat(frame.path("origin").asString()).isEqualTo(relay.origin());
        assertThat(frame.path("event").path("content").asString()).as("저장된 마스킹 본문만").isEqualTo("전화 010-****-****");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void redisFailureKeepsLocalMessageDeliveryAndLogsNoContent(CapturedOutput output) {
        String contentMarker = "RelayBodyProbe";
        String failureDetailMarker = "RelayFailureProbe";
        var event = ConversationStreamEvent.messageCreated(11L, 500L, 4, MessageAuthorType.CUSTOMER,
            MessageStatus.COMPLETED, contentMarker + " synthetic support message [EMAIL]");
        doThrow(new RedisConnectionFailureException(failureDetailMarker + " relay-probe@example.test"))
            .when(redis).convertAndSend(anyString(), anyString());

        assertThatCode(() -> relay.publish(event)).doesNotThrowAnyException();

        verify(local).publishEvent(event);
        assertThat(output.getAll())
            .contains("SUPPORT_STREAM_RELAY_PUBLISH_FAILED type=MESSAGE_CREATED conversationId=11 error=RedisConnectionFailureException")
            .doesNotContain(contentMarker, failureDetailMarker, "relay-probe@example.test");
    }

    @Test
    void framesFromOtherInstancesAreDeliveredLocallyRoundTripping() {
        ConversationEventRedisRelayAdapter other = new ConversationEventRedisRelayAdapter(mock(ApplicationEventPublisher.class), redis, JSON);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        other.publish(CREATED);
        other.publish(STATUS);
        other.publish(SHIPMENT_ANSWER);
        other.publish(FAQ_ANSWER);
        verify(redis, org.mockito.Mockito.times(4)).convertAndSend(eq(ConversationEventRedisRelayAdapter.CHANNEL), payload.capture());

        payload.getAllValues().forEach(value -> relay.onMessage(message(value), null));

        verify(local).publishEvent(CREATED);
        verify(local).publishEvent(STATUS);
        verify(local).publishEvent(SHIPMENT_ANSWER);
        verify(local).publishEvent(FAQ_ANSWER);
    }

    /** 답변 조각(#222)은 기존 구성요소만으로 오간다 — 이전 버전 인스턴스가 다른 이벤트까지 못 읽게 되면 안 된다. */
    @Test
    void answerDeltaAndDiscardRoundTripWithoutNewComponentsOrContentInToString() {
        var other = new ConversationEventRedisRelayAdapter(mock(ApplicationEventPublisher.class), redis, JSON);
        var delta = ConversationStreamEvent.answerDelta(11L, 500L, 4, 12, "\n둘째 줄: 본문 표식.");
        var discarded = ConversationStreamEvent.answerDiscarded(11L, 500L, 4);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        other.publish(delta);
        other.publish(discarded);
        other.publish(CREATED);
        verify(redis, org.mockito.Mockito.times(3)).convertAndSend(eq(ConversationEventRedisRelayAdapter.CHANNEL), payload.capture());

        payload.getAllValues().forEach(value -> relay.onMessage(message(value), null));

        ArgumentCaptor<Object> received = ArgumentCaptor.forClass(Object.class);
        verify(local, org.mockito.Mockito.times(3)).publishEvent(received.capture());
        assertThat(received.getAllValues()).containsExactly(delta, discarded, CREATED);
        var restored = (ConversationStreamEvent) received.getAllValues().getFirst();
        assertThat(restored.deltaIndex()).isEqualTo(12);
        assertThat(restored.deltaText()).isEqualTo("\n둘째 줄: 본문 표식.");
        assertThat(restored.messageId()).isEqualTo(500L);
        assertThat(restored.seq()).isEqualTo(4);
        assertThat(restored.toString()).doesNotContain("본문 표식");
        assertThat(JSON.readTree(payload.getAllValues().getFirst()).path("event").propertyNames())
            .containsExactlyInAnyOrder("type", "conversationId", "seq", "messageId", "authorType", "messageStatus", "content", "conversationStatus");
    }

    /** 새 유형을 모르는 인스턴스도 이렇게 그 이벤트만 버린다. 번호가 없는 조각도 연결까지 가지 않는다. */
    @Test
    void unknownTypeAndMalformedDeltaDropOnlyThatEvent() {
        relay.onMessage(message("{\"origin\":\"x\",\"event\":{\"type\":\"SOMETHING_NEW\",\"conversationId\":11,\"seq\":4}}"), null);
        relay.onMessage(message("{\"origin\":\"x\",\"event\":{\"type\":\"ANSWER_DELTA\",\"conversationId\":11,\"seq\":4,\"messageId\":500,\"content\":\"no index\"}}"), null);

        verify(local, never()).publishEvent(any(Object.class));
    }

    @Test
    void ownFramesAndUndecodableFramesAreIgnored() {
        relay.publish(CREATED);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(anyString(), payload.capture());
        org.mockito.Mockito.clearInvocations(local);

        relay.onMessage(message(payload.getValue()), null);
        relay.onMessage(message("not json"), null);
        relay.onMessage(message("{\"origin\":\"x\"}"), null);

        verify(local, never()).publishEvent(any(Object.class));
    }

    /** 탈퇴 회원 연결 끊기(#1932)는 새 채널로만 나간다 — 이전 버전 인스턴스가 듣는 대화 채널에는 모르는 모양을 싣지 않는다. */
    @Test
    void memberDisconnectUsesItsOwnChannelAndRoundTripsToOtherInstances() {
        ApplicationEventPublisher otherLocal = mock(ApplicationEventPublisher.class);
        ConversationEventRedisRelayAdapter other = new ConversationEventRedisRelayAdapter(otherLocal, redis, JSON);
        var disconnect = new ConversationStreamMemberDisconnect(7L);

        relay.disconnectMember(7L);

        verify(local).publishEvent(disconnect);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq("support:events:member-disconnect"), payload.capture());
        verify(redis, never()).convertAndSend(eq(ConversationEventRedisRelayAdapter.CHANNEL), any());
        var frame = JSON.readTree(payload.getValue());
        assertThat(frame.propertyNames()).containsExactlyInAnyOrder("origin", "memberId");
        assertThat(frame.path("memberId").asLong()).isEqualTo(7L);

        other.onMemberDisconnect(message(payload.getValue()), null);
        verify(otherLocal).publishEvent(disconnect);
        relay.onMemberDisconnect(message(payload.getValue()), null);
        verify(local, org.mockito.Mockito.times(1)).publishEvent(any(Object.class));
    }

    /** 이 인스턴스의 연결은 Redis 와 무관하게 끊고, 내보내기 실패는 호출자가 이벤트 아이디와 함께 남기게 올린다. */
    @Test
    void memberDisconnectReachesLocalConnectionsBeforeTheRedisFailureIsRaised() {
        doThrow(new RedisConnectionFailureException("synthetic")).when(redis).convertAndSend(anyString(), anyString());

        assertThatThrownBy(() -> relay.disconnectMember(7L)).isInstanceOf(RedisConnectionFailureException.class);

        verify(local).publishEvent(new ConversationStreamMemberDisconnect(7L));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void undecodableMemberDisconnectFramesAreIgnoredWithoutLoggingThem(CapturedOutput output) {
        relay.onMemberDisconnect(message("not json RelayBodyProbe"), null);
        relay.onMemberDisconnect(message("null"), null);
        relay.onMemberDisconnect(message("{\"origin\":\"x\"}"), null);
        relay.onMemberDisconnect(message("{\"origin\":\"x\",\"memberId\":-1840000000000000001}"), null);

        verify(local, never()).publishEvent(any(Object.class));
        assertThat(output.getAll()).contains("SUPPORT_STREAM_RELAY_DECODE_FAILED type=MEMBER_DISCONNECT")
            .doesNotContain("RelayBodyProbe", "1840000000000000001");
        assertThat(new ConversationStreamMemberDisconnect(1840000000000000001L)).asString().doesNotContain("1840000000000000001");
        assertThat(new ConversationEventRedisRelayAdapter.MemberDisconnectFrame("x", 1840000000000000001L)).asString().doesNotContain("1840000000000000001");
    }

    @Test
    void exactlyOnePublisherIsActiveForTheRelaySwitchAndLocalIsTheDefault() {
        ConditionalOnProperty relayGate = ConversationEventRedisRelayAdapter.class.getAnnotation(ConditionalOnProperty.class);
        ConditionalOnProperty containerGate = SupportStreamRelayConfig.class.getAnnotation(ConditionalOnProperty.class);
        ConditionalOnProperty localGate = ConversationEventLocalPublishAdapter.class.getAnnotation(ConditionalOnProperty.class);

        assertThat(relayGate.name()).containsExactly("support.stream.relay.enabled");
        assertThat(containerGate.name()).containsExactly("support.stream.relay.enabled");
        assertThat(localGate.name()).containsExactly("support.stream.relay.enabled");
        assertThat(relayGate.havingValue()).isEqualTo("true");
        assertThat(relayGate.matchIfMissing()).isFalse();
        assertThat(containerGate.havingValue()).isEqualTo("true");
        assertThat(localGate.havingValue()).isEqualTo("false");
        assertThat(localGate.matchIfMissing()).isTrue();
    }

    private static Message message(String body) {
        Message message = mock(Message.class);
        when(message.getBody()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        return message;
    }
}
