package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.conversation.adapter.in.event.MemberWithdrawnEventListener;
import com.commercefoundry.domainlayer.conversation.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.util.Map;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;

/** 고객 탈퇴 소비 스위치(#1932) — 메시징과 전용 스위치가 모두 켜질 때만 리스너와 토픽 확인이 등록된다. 값은 실제 application.yml 로 읽는다. */
class MemberWithdrawnConsumerConfigTest {

    private static final String SWITCH = "support.member-withdrawn.consumer.enabled";

    private final KafkaAdmin admin = mock(KafkaAdmin.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(MemberWithdrawnConsumerConfig.class, ListenerBeans.class, MemberWithdrawnEventListener.class)
        .withBean(KafkaAdmin.class, () -> admin).withBean(TopicNames.class, () -> new TopicNames("test", "support"));

    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false"})
    @DisplayName("둘 중 하나라도 꺼져 있으면 리스너도 토픽 확인도 없다")
    void eitherSwitchOffRegistersNothing(String messaging, String consumer) {
        withApplicationYml(Map.of("MESSAGING_ENABLED", messaging, "SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED", consumer)).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(MemberWithdrawnEventListener.class).doesNotHaveBean("memberWithdrawnTopicsVerifier");
            assertThat(context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainers()).isEmpty();
            verify(admin, never()).describeTopics(any(String[].class));
        });
    }

    @Test
    @DisplayName("환경 변수가 없으면 꺼짐이고, 메시징만 켠 환경에 새 토픽을 요구하지 않는다")
    void applicationYmlDefaultIsOff() {
        withApplicationYml(Map.of("MESSAGING_ENABLED", "true")).run(context -> {
            assertThat(context.getEnvironment().getProperty(SWITCH)).isEqualTo("false");
            assertThat(context).hasNotFailed().doesNotHaveBean(MemberWithdrawnEventListener.class).doesNotHaveBean("memberWithdrawnTopicsVerifier");
            assertThat(Binder.get(context.getEnvironment()).bind("commerce.messaging", MessagingProperties.class).get().requiredTopics())
                .containsExactly("support.conversation-handoff-requested", "support.conversation-handoff-requested.dlt");
        });
    }

    @Test
    @DisplayName("둘 다 켜면 auth 토픽과 DLT 를 확인하고 정해진 토픽 · 그룹으로 리스너를 등록한다")
    void bothSwitchesOnRegisterListenerAndVerifyTopics() {
        when(admin.describeTopics(any(String[].class))).thenReturn(Map.of());
        withApplicationYml(Map.of("MESSAGING_ENABLED", "true", "SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED", "true")).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MemberWithdrawnEventListener.class);
            var container = context.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("support-member-withdrawn");
            assertThat(container.getContainerProperties().getTopics()).containsExactly("test.auth.member-withdrawn");
            assertThat(container.getGroupId()).isEqualTo("test.support.member-withdrawn");
            verify(admin).describeTopics("test.auth.member-withdrawn", "test.auth.member-withdrawn.dlt");
        });
    }

    @Test
    @DisplayName("둘 다 켰는데 토픽을 확인하지 못하면 기동하지 않는다")
    void missingTopicFailsStartup() {
        when(admin.describeTopics(any(String[].class))).thenThrow(new IllegalStateException("missing"));
        withApplicationYml(Map.of("MESSAGING_ENABLED", "true", "SUPPORT_MEMBER_WITHDRAWN_CONSUMER_ENABLED", "true"))
            .run(context -> assertThat(context).hasFailed());
    }

    private ApplicationContextRunner withApplicationYml(Map<String, Object> environment) {
        return runner.withPropertyValues("spring.config.location=classpath:/application.yml").withInitializer(context -> {
            String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            context.getEnvironment().getPropertySources().replace(name, new SystemEnvironmentPropertySource(name, environment));
            new ConfigDataApplicationContextInitializer().initialize(context);
        });
    }

    /** {@code @Configuration} 으로 두면 {@code com.commercefoundry} 를 직접 훑는 다른 시험 컨텍스트에 이 빈들이 섞인다. */
    @TestConfiguration(proxyBeanMethods = false)
    @EnableKafka
    static class ListenerBeans {

        @Bean
        EventEnvelopeCodec eventEnvelopeCodec() {
            return new EventEnvelopeCodec(65_536);
        }

        @Bean
        MemberWithdrawnEventUseCase memberWithdrawnEventUseCase() {
            return mock(MemberWithdrawnEventUseCase.class);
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
