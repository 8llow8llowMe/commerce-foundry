package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.WithdrawalProperties;
import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.util.List;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * 탈퇴를 켤 때만 탈퇴 이벤트 토픽을 요구한다. {@code required-topics} 에 넣으면 탈퇴를 끈 채 메시징만 쓰는 환경도 토픽이 없어 뜨지 않는다.
 *
 * <p>스위치는 바인딩된 값으로 본다 — {@code @ConditionalOnProperty} 는 {@code on} · {@code 1} 을 켜짐으로 보지 않아, 탈퇴는 켜지고 확인만 빠진다.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class MemberWithdrawalTopicsConfig {

    @Bean
    RequiredTopicsVerifier memberWithdrawalTopicsVerifier(
        MessagingProperties messagingProperties, WithdrawalProperties withdrawalProperties, KafkaAdmin kafkaAdmin, TopicNames topicNames
    ) {
        if (withdrawalProperties.enabled() && !messagingProperties.enabled()) {
            log.warn("회원 탈퇴는 켜져 있고 메시징은 꺼져 있습니다 — 탈퇴 이벤트가 outbox 에 쌓이기만 하고 다른 서비스로 나가지 않습니다");
        }
        Stream<String> topics = withdrawalProperties.enabled() && messagingProperties.enabled()
            ? Stream.of("auth.member-withdrawn", "auth.member-withdrawn.dlt")
            : Stream.empty();
        return new RequiredTopicsVerifier(kafkaAdmin, topics.map(topicNames::qualified).toList());
    }
}
