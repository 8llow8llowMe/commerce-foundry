package com.commercefoundry.global.config;

import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/** 탈퇴 이벤트 소비를 켠 때만 토픽과 DLT 가 있는지 기동 때 확인한다 (#1926). */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"commerce.messaging.enabled", "order.member-withdrawal.consumer.enabled"}, havingValue = "true")
public class MemberWithdrawalConsumerConfig {

    @Bean
    RequiredTopicsVerifier memberWithdrawnTopicsVerifier(KafkaAdmin kafkaAdmin, TopicNames topicNames) {
        return new RequiredTopicsVerifier(kafkaAdmin,
            List.of("auth.member-withdrawn", "auth.member-withdrawn.dlt").stream().map(topicNames::qualified).toList());
    }
}
