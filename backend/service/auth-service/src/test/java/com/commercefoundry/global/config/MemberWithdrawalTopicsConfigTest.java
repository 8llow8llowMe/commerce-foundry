package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.global.properties.WithdrawalProperties;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.properties.MessagingProperties;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.KafkaAdmin;

class MemberWithdrawalTopicsConfigTest {

    private static final String VERIFIER = "memberWithdrawalTopicsVerifier";

    private final KafkaAdmin admin = mock(KafkaAdmin.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(MemberWithdrawalTopicsConfig.class, Properties.class)
        .withPropertyValues("commerce.messaging.namespace=commerce-foundry.test", "commerce.messaging.service=auth")
        .withBean(KafkaAdmin.class, () -> admin).withBean(TopicNames.class, () -> new TopicNames("commerce-foundry.test", "auth"));

    @ParameterizedTest(name = "messaging={0}, withdrawal={1}")
    @CsvSource({"true, false", "false, true", "false, false"})
    @DisplayName("메시징과 탈퇴 중 하나라도 꺼져 있으면 토픽을 확인하지 않는다")
    void anyGateOff(boolean messaging, boolean withdrawal) {
        runner.withPropertyValues("commerce.messaging.enabled=" + messaging, "auth.withdrawal.enabled=" + withdrawal).run(context -> {
            assertThat(context).hasNotFailed();
            verify(admin, never()).describeTopics(any(String[].class));
        });
    }

    @Test
    @DisplayName("탈퇴 스위치가 없는(기본) 환경은 메시징만 켜도 토픽을 확인하지 않는다")
    void withdrawalUnset() {
        runner.withPropertyValues("commerce.messaging.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            verify(admin, never()).describeTopics(any(String[].class));
        });
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"true", "on", "1"})
    @DisplayName("둘 다 켜면 탈퇴 토픽과 DLT 를 확인한다. 켜짐으로 읽히는 다른 표기도 같다")
    void bothOn(String on) {
        when(admin.describeTopics(any(String[].class))).thenReturn(Map.of());

        runner.withPropertyValues("commerce.messaging.enabled=" + on, "auth.withdrawal.enabled=" + on).run(context -> {
            assertThat(context).hasNotFailed().hasBean(VERIFIER);
            verify(admin).describeTopics("commerce-foundry.test.auth.member-withdrawn", "commerce-foundry.test.auth.member-withdrawn.dlt");
        });
    }

    @Test
    @DisplayName("둘 다 켰는데 토픽이 없으면 기동하지 않는다")
    void topicMissing() {
        when(admin.describeTopics(any(String[].class))).thenThrow(new IllegalStateException("MISSING_TOPIC_PRIVATE_SENTINEL"));

        runner.withPropertyValues("commerce.messaging.enabled=true", "auth.withdrawal.enabled=true").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasMessageNotContaining("MISSING_TOPIC_PRIVATE_SENTINEL");
        });
    }

    @EnableConfigurationProperties({MessagingProperties.class, WithdrawalProperties.class})
    static class Properties {
    }
}
