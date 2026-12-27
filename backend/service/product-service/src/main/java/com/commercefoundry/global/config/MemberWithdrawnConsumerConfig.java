package com.commercefoundry.global.config;

import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * 고객 탈퇴 이벤트 소비 스위치(#1927). 메시징과 전용 스위치가 모두 켜질 때만 auth 소유 토픽 {@code auth.member-withdrawn} 와 {@code .dlt} 를 요구한다 —
 * 공용 {@code required-topics} 에 넣으면 메시징만 켠 환경이 이 토픽 없이 뜨지 못한다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = {"commerce.messaging.enabled", "product.member-withdrawn.consumer.enabled"})
public class MemberWithdrawnConsumerConfig {

    @Bean
    RequiredTopicsVerifier memberWithdrawnTopicsVerifier(KafkaAdmin kafkaAdmin, TopicNames topicNames) {
        return new RequiredTopicsVerifier(kafkaAdmin,
            List.of(topicNames.qualified("auth.member-withdrawn"), topicNames.qualified("auth.member-withdrawn.dlt")));
    }
}
