package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.redis.ConversationEventRedisRelayAdapter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 상담 이벤트 인스턴스 간 전달 구독 (#470 PR-1b) — {@code support.stream.relay.enabled=true} 일 때만 Redis 채널을 듣는다.
 * 구독이 끊기면 컨테이너가 다시 붙고, 그 사이 놓친 이벤트는 연결의 순번 빈틈 복구가 메운다.
 * 탈퇴한 회원의 연결 끊기(#1932)는 탈퇴 이벤트 소비 스위치와 무관하게 늘 듣는다 — 소비를 켜기 전에 모든 인스턴스가 받을 준비를 끝내게.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ConversationEventRedisRelayAdapter.ENABLED_PROPERTY, havingValue = "true")
public class SupportStreamRelayConfig {

    @Bean
    RedisMessageListenerContainer supportStreamRelayContainer(RedisConnectionFactory connectionFactory, ConversationEventRedisRelayAdapter relay) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(relay, new ChannelTopic(ConversationEventRedisRelayAdapter.CHANNEL));
        container.addMessageListener(relay::onMemberDisconnect, new ChannelTopic(ConversationEventRedisRelayAdapter.MEMBER_DISCONNECT_CHANNEL));
        return container;
    }
}
