package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.service.DltAlertEventFacade;
import com.commercefoundry.messaging.event.TopicNames;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;

/** DLT 알림이 켜진 환경의 기동 (#1931) — 탈퇴 정리 실패 토픽은 그 스위치를 켠 환경에서만 있어야 한다. */
class DltAlertConfigTest {

    private static final String MEMBER_WITHDRAWN = "dlt.test.auth.member-withdrawn.dlt";
    private static final List<String> EXISTING = DltAlertEventFacade.TOPICS.stream().map(topic -> "dlt.test." + topic).toList();

    private final KafkaAdmin admin = mock(KafkaAdmin.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(DltAlertConfig.class)
        .withBean(KafkaAdmin.class, () -> admin)
        .withBean(ConsumerFactory.class, () -> mock(ConsumerFactory.class))
        .withBean(TopicNames.class, () -> new TopicNames("dlt.test", "operations"))
        .withPropertyValues("operations.notifications.dlt-alert.enabled=true", "commerce.messaging.enabled=true");

    @Test
    void alreadyEnabledEnvironmentStartsWithoutTheNewTopic() {
        existingTopics(EXISTING);

        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean("dltAlertTopics")).isEqualTo(EXISTING);
        });
        verify(admin).describeTopics(EXISTING.toArray(String[]::new));
    }

    @Test
    void switchOnSubscribesToTheNewTopicToo() {
        var all = new ArrayList<>(EXISTING);
        all.add(MEMBER_WITHDRAWN);
        existingTopics(all);

        runner.withPropertyValues("operations.notifications.dlt-alert.member-withdrawn-enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean("dltAlertTopics")).isEqualTo(all);
        });
    }

    @Test
    void switchOnWithoutTheTopicFailsStartupAndNamesIt() {
        existingTopics(EXISTING);

        runner.withPropertyValues("operations.notifications.dlt-alert.member-withdrawn-enabled=true")
            .run(context -> assertThat(context).getFailure().hasMessageContaining(MEMBER_WITHDRAWN));
    }

    private void existingTopics(List<String> topics) {
        when(admin.describeTopics(any(String[].class))).thenAnswer(call -> {
            if (!Set.copyOf(topics).containsAll(List.<Object>of(call.getArguments()))) {
                throw new IllegalStateException("unknown topic");
            }
            return Map.of();
        });
    }
}
