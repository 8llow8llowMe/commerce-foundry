package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.payment.adapter.in.event.OrderExpiredEventListener;
import com.commercefoundry.domainlayer.payment.application.port.in.OrderExpiredEventUseCase;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.Map;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;

/** 주문 만료 소비 게이트(#892) — 메시징과 전용 게이트가 모두 켜질 때만 리스너와 토픽 확인이 등록된다. */
class PaymentOrderExpiryConsumerConfigTest {

    final KafkaAdmin admin = mock(KafkaAdmin.class);
    final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(PaymentOrderExpiryConsumerConfig.class, ListenerBeans.class, OrderExpiredEventListener.class)
        .withBean(KafkaAdmin.class, () -> admin).withBean(TopicNames.class, () -> new TopicNames("test", "payment"));

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false"})
    void eitherGateOffRegistersNoConsumerOrRequiredTopics(boolean messaging, boolean consumer) {
        runner.withPropertyValues("commerce.messaging.enabled=" + messaging, "payment.order-expiry.consumer.enabled=" + consumer).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(OrderExpiredEventListener.class).doesNotHaveBean("orderExpiredTopicsVerifier");
            assertThat(context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers()).isEmpty();
            verify(admin, never()).describeTopics(any(String[].class));
        });
    }

    @Test
    void absentConsumerGateIsOffEvenWithMessagingOn() {
        runner.withPropertyValues("commerce.messaging.enabled=true").run(context ->
            assertThat(context).hasNotFailed().doesNotHaveBean(OrderExpiredEventListener.class).doesNotHaveBean("orderExpiredTopicsVerifier"));
    }

    @Test
    void bothGatesSubscribeOrderExpiredWithOwnGroup() {
        when(admin.describeTopics(any(String[].class))).thenReturn(Map.of());
        runner.withPropertyValues("commerce.messaging.enabled=true", "payment.order-expiry.consumer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(OrderExpiredEventListener.class);
            var container = context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("payment-order-expiry");
            assertThat(container.getContainerProperties().getTopics()).containsExactly("test.order.order-expired");
            // product-service 선점 해제 컨슈머와 그룹이 달라야 두 서비스가 같은 이벤트를 각각 받는다
            assertThat(container.getGroupId()).isEqualTo("test.payment.order-expiry");
            verify(admin).describeTopics("test.order.order-expired", "test.order.order-expired.dlt");
        });
    }

    @Test
    void missingRequiredTopicFailsStartupWithoutPrivateCause() {
        when(admin.describeTopics(any(String[].class))).thenThrow(new IllegalStateException("PRIVATE_KAFKA_SENTINEL"));
        runner.withPropertyValues("commerce.messaging.enabled=true", "payment.order-expiry.consumer.enabled=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasMessageNotContaining("PRIVATE_KAFKA_SENTINEL");
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableKafka
    static class ListenerBeans {
        @Bean
        EventEnvelopeCodec eventEnvelopeCodec() {
            return new EventEnvelopeCodec(65536);
        }

        @Bean
        OrderExpiredEventUseCase orderExpiredEventUseCase() {
            return mock(OrderExpiredEventUseCase.class);
        }

        @Bean
        ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory() {
            var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(Map.of("bootstrap.servers", "127.0.0.1:1"),
                new StringDeserializer(), new StringDeserializer()));
            factory.setAutoStartup(false);
            return factory;
        }
    }
}
