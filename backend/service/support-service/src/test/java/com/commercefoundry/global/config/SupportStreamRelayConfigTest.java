package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.out.redis.ConversationEventRedisRelayAdapter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.SubscriptionListener;

/** 인스턴스 간 전달을 켜면 대화 채널과 탈퇴 회원 연결 끊기 채널을 모두 듣는다 — 탈퇴 이벤트 소비 스위치와는 무관하다(#1932). */
class SupportStreamRelayConfigTest {

    @Test
    @DisplayName("소비 스위치가 꺼져 있어도 끊기 채널을 구독한다")
    void subscribesToBothChannelsRegardlessOfTheConsumerSwitch() {
        RedisConnection connection = mock(RedisConnection.class);
        RedisConnectionFactory connections = mock(RedisConnectionFactory.class);
        when(connections.getConnection()).thenReturn(connection);
        List<String> channels = new CopyOnWriteArrayList<>();
        // 구독을 확인해 주지 않으면 컨테이너가 기동 때 시간 제한까지 기다린다
        doAnswer(invocation -> {
            for (byte[] channel : Arrays.copyOfRange(invocation.getArguments(), 1, invocation.getArguments().length, byte[][].class)) {
                channels.add(new String(channel, StandardCharsets.UTF_8));
                ((SubscriptionListener) invocation.getArgument(0)).onChannelSubscribed(channel, channels.size());
            }
            return null;
        }).when(connection).subscribe(any(), any(byte[][].class));

        new ApplicationContextRunner().withUserConfiguration(SupportStreamRelayConfig.class)
            .withBean(RedisConnectionFactory.class, () -> connections)
            .withBean(ConversationEventRedisRelayAdapter.class, () -> mock(ConversationEventRedisRelayAdapter.class))
            .withPropertyValues("support.stream.relay.enabled=true", "support.member-withdrawn.consumer.enabled=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(channels).containsExactlyInAnyOrder("support:events:conversation", "support:events:member-disconnect");
            });
    }
}
