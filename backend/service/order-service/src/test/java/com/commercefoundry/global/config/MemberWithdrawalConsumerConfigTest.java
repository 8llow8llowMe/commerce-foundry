package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.cart.adapter.in.event.MemberWithdrawnEventListener;
import com.commercefoundry.domainlayer.cart.application.port.in.MemberWithdrawnEventUseCase;
import com.commercefoundry.messaging.event.EventEnvelopeCodec;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaAdmin;

/** 탈퇴 이벤트 소비 스위치 (#1926) — 두 설정이 모두 켜져야 토픽을 확인하고 받는다. */
class MemberWithdrawalConsumerConfigTest {

    private final KafkaAdmin admin = mock(KafkaAdmin.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(MemberWithdrawalConsumerConfig.class, MemberWithdrawnEventListener.class)
        .withBean(KafkaAdmin.class, () -> admin).withBean(TopicNames.class, () -> new TopicNames("commerce-foundry.test", "order"))
        .withBean(EventEnvelopeCodec.class, () -> new EventEnvelopeCodec(65536))
        .withBean(MemberWithdrawnEventUseCase.class, () -> mock(MemberWithdrawnEventUseCase.class));

    @ParameterizedTest
    @CsvSource({"true,", "true,false", "false,true"})
    void neitherListensNorRequiresTopicsUnlessBothSwitchesAreOn(String messaging, String consumer) {
        runner.withPropertyValues("commerce.messaging.enabled=" + messaging)
            .withPropertyValues(consumer == null ? new String[0] : new String[] {"order.member-withdrawal.consumer.enabled=" + consumer})
            .run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(MemberWithdrawnEventListener.class).doesNotHaveBean("memberWithdrawnTopicsVerifier");
                verify(admin, never()).describeTopics(any(String[].class));
            });
    }

    @Test
    void bothSwitchesOnVerifyTopicAndDltThenListen() {
        when(admin.describeTopics(any(String[].class))).thenReturn(Map.of());
        runner.withPropertyValues("commerce.messaging.enabled=true", "order.member-withdrawal.consumer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(MemberWithdrawnEventListener.class);
            verify(admin).describeTopics("commerce-foundry.test.auth.member-withdrawn", "commerce-foundry.test.auth.member-withdrawn.dlt");
        });
    }

    @Test
    void missingTopicFailsStartup() {
        when(admin.describeTopics(any(String[].class))).thenThrow(new IllegalStateException("missing"));
        runner.withPropertyValues("commerce.messaging.enabled=true", "order.member-withdrawal.consumer.enabled=true")
            .run(context -> assertThat(context).hasFailed());
    }
}
