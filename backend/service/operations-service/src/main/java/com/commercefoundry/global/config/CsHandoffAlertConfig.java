package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.notification.adapter.in.event.dto.ConversationHandoffRequestedMessage;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import com.commercefoundry.messaging.config.RequiredTopicsVerifier;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * 상담원 이관 알림 (#471-B2). 게이트와 메시징이 모두 켜져 있으면 기동 때 support 의 이관 토픽과 DLT 가 있는지 본다 — 없으면 뜨지 않는다
 * (DLT 가 없으면 재시도를 다 쓴 레코드를 보내지 못해 그 파티션이 멈춘다, messaging-core README).
 */
@Configuration
@EnableConfigurationProperties(CsHandoffAlertProperties.class)
public class CsHandoffAlertConfig {

    @Bean
    @ConditionalOnBooleanProperty(name = {"operations.notifications.cs-handoff-alert.enabled", "commerce.messaging.enabled"})
    public RequiredTopicsVerifier csHandoffAlertTopicsVerifier(KafkaAdmin admin, TopicNames names) {
        String topic = names.topic(ConversationHandoffRequestedMessage.PRODUCER, ConversationHandoffRequestedMessage.EVENT_TYPE);
        return new RequiredTopicsVerifier(admin, List.of(topic, topic + ".dlt"));
    }
}
