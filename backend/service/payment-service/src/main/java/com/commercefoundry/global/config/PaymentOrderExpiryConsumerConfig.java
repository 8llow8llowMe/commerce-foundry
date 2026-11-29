package com.commercefoundry.global.config;

import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * 주문 만료 이벤트 소비 게이트(#892). 게이트가 열릴 때만 order 소유 토픽 {@code order.order-expired} 와 {@code .dlt} 를 요구한다 — 앱은 토픽을 만들지 않고,
 * 없으면 기동을 거절한다. 메시징만 켜진 인스턴스에는 이 토픽을 새로 요구하지 않는다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"commerce.messaging.enabled", "payment.order-expiry.consumer.enabled"}, havingValue = "true")
public class PaymentOrderExpiryConsumerConfig {

    @Bean
    RequiredTopicsVerifier orderExpiredTopicsVerifier(KafkaAdmin kafkaAdmin, TopicNames topicNames) {
        return new RequiredTopicsVerifier(kafkaAdmin, List.of("order.order-expired", "order.order-expired.dlt").stream().map(topicNames::qualified).toList());
    }
}
