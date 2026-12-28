package com.commercefoundry.domainlayer.conversation.adapter.out.redis;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventPublishPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamMemberDisconnect;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 인스턴스 간 대화 이벤트 전달 (#470 PR-1b, 설계 5) — 커밋 뒤 이벤트를 이 인스턴스 연결에 바로 넘기고, Redis 채널 {@code support:events:conversation} 에도 낸다.
 * 다른 인스턴스가 낸 것은 받아서 이 인스턴스 연결에 넘긴다. 자기가 낸 것은 출처 아이디로 걸러 두 번 넘기지 않는다.
 *
 * <p>pub/sub 은 최대 한 번 전달이다 — 놓친 이벤트는 연결이 순번 빈틈을 보고 DB 에서 다시 읽어 메운다(WebSocket 핸들러). Redis 가 죽어도 이 인스턴스
 * 연결에는 그대로 전달하고, 내보내기 실패는 요청을 실패시키지 않는다(이미 커밋됨). 로그에는 유형 · 대화 아이디만 남기고 본문을 싣지 않는다.
 *
 * <p>탈퇴한 회원의 연결 끊기(#1932)는 채널 {@code support:events:member-disconnect} 로 따로 보낸다 — 대화 이벤트의 모양은 대화 아이디 기준이라 바꾸지 않는다.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = ConversationEventRedisRelayAdapter.ENABLED_PROPERTY, havingValue = "true")
public class ConversationEventRedisRelayAdapter implements ConversationEventPublishPort, MessageListener {

    public static final String ENABLED_PROPERTY = "support.stream.relay.enabled";
    public static final String CHANNEL = "support:events:conversation";
    public static final String MEMBER_DISCONNECT_CHANNEL = "support:events:member-disconnect";

    private final ApplicationEventPublisher applicationEventPublisher;
    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;
    /** 이 프로세스의 출처 아이디 — 기동마다 새로 만든다. */
    private final String origin = UUID.randomUUID().toString();

    public ConversationEventRedisRelayAdapter(ApplicationEventPublisher applicationEventPublisher, StringRedisTemplate redis, JsonMapper jsonMapper) {
        this.applicationEventPublisher = applicationEventPublisher;
        this.redis = redis;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void publish(ConversationStreamEvent event) {
        applicationEventPublisher.publishEvent(event);
        try {
            redis.convertAndSend(CHANNEL, jsonMapper.writeValueAsString(new RelayFrame(origin, event)));
        } catch (RuntimeException exception) {
            log.warn("SUPPORT_STREAM_RELAY_PUBLISH_FAILED type={} conversationId={} error={}", event.type(), event.conversationId(),
                exception.getClass().getSimpleName());
        }
    }

    @Override
    public void disconnectMember(long memberId) {
        applicationEventPublisher.publishEvent(new ConversationStreamMemberDisconnect(memberId));
        redis.convertAndSend(MEMBER_DISCONNECT_CHANNEL, jsonMapper.writeValueAsString(new MemberDisconnectFrame(origin, memberId)));
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        RelayFrame frame;
        try {
            frame = jsonMapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), RelayFrame.class);
        } catch (RuntimeException exception) {
            log.warn("SUPPORT_STREAM_RELAY_DECODE_FAILED error={}", exception.getClass().getSimpleName());
            return;
        }
        if (frame.event() == null || origin.equals(frame.origin())) {
            return;
        }
        applicationEventPublisher.publishEvent(frame.event());
    }

    /** {@link #MEMBER_DISCONNECT_CHANNEL} 수신. 자기가 낸 신호는 이미 전달했으므로 거른다. */
    public void onMemberDisconnect(Message message, byte[] pattern) {
        ConversationStreamMemberDisconnect disconnect;
        try {
            MemberDisconnectFrame frame = jsonMapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), MemberDisconnectFrame.class);
            if (origin.equals(frame.origin())) {
                return;
            }
            disconnect = new ConversationStreamMemberDisconnect(frame.memberId());
        } catch (RuntimeException exception) {
            log.warn("SUPPORT_STREAM_RELAY_DECODE_FAILED type=MEMBER_DISCONNECT error={}", exception.getClass().getSimpleName());
            return;
        }
        applicationEventPublisher.publishEvent(disconnect);
    }

    String origin() {
        return origin;
    }

    /** 채널에 싣는 형태 — 출처 아이디와 이벤트(본문은 저장된 마스킹 값). */
    public record RelayFrame(String origin, ConversationStreamEvent event) {
        @Override
        public String toString() {
            return "RelayFrame[origin=" + origin + ", event=" + event + "]";
        }
    }

    /** 끊기 채널에 싣는 형태 — 출처 아이디와 회원 아이디뿐이다. */
    public record MemberDisconnectFrame(String origin, long memberId) {
        @Override
        public String toString() {
            return "MemberDisconnectFrame[origin=" + origin + "]";
        }
    }
}
