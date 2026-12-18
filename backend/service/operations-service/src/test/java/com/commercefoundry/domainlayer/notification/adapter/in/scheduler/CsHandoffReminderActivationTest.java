package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.commercefoundry.domainlayer.notification.application.port.in.CsHandoffReminderSchedulerUseCase;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import com.commercefoundry.global.config.CsHandoffAlertConfig;
import com.commercefoundry.global.config.CsHandoffReminderConfig;
import com.commercefoundry.global.properties.CsHandoffAlertProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;

/** 상담 장기 미수락 재알림(#471 PR-2b) 활성화 게이트 — 닫힌 기본값, 두 게이트가 다 켜져야 전용 1스레드 스케줄러에 하나만 등록, 설정 범위 검증. */
class CsHandoffReminderActivationTest {
    private static final String PREFIX = "operations.notifications.cs-handoff-alert.";
    private final CsHandoffReminderSchedulerUseCase useCase = mock(CsHandoffReminderSchedulerUseCase.class);
    private final TaskScheduler sharedScheduler = mock(TaskScheduler.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(CsHandoffReminderSchedulerUseCase.class, () -> useCase)
        .withBean("taskScheduler", TaskScheduler.class, () -> sharedScheduler)
        .withUserConfiguration(CsHandoffAlertConfig.class, CsHandoffReminderConfig.class, CsHandoffReminderScheduler.class, Scheduling.class);

    @Test
    void absentFlagsRegisterNothing() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(CsHandoffReminderScheduler.class).doesNotHaveBean("csHandoffReminderTaskScheduler");
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
            var properties = context.getBean(CsHandoffAlertProperties.class);
            assertThat(properties.reminder().enabled()).isFalse();
            assertThat(properties.reminderActive()).isFalse();
            verifyNoInteractions(useCase, sharedScheduler);
        });
    }

    /** 한쪽만 켜면 기동은 하되 아무것도 등록하지 않는다 — 재알림만 켜서 첫 알림 없이 재알림만 나가거나, 이관 알림만 켜서 재알림이 도는 조합을 막는다. */
    @Test
    void eitherGateAloneRegistersNothing() {
        for (var flags : List.of(new String[] {PREFIX + "enabled=true"}, new String[] {PREFIX + "reminder.enabled=true"},
            new String[] {PREFIX + "enabled=true", PREFIX + "reminder.enabled=false"})) {
            runner.withPropertyValues(flags).run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(CsHandoffReminderScheduler.class).doesNotHaveBean("csHandoffReminderTaskScheduler");
                assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
                assertThat(context.getBean(CsHandoffAlertProperties.class).reminderActive()).isFalse();
                verifyNoInteractions(useCase, sharedScheduler);
            });
        }
    }

    @Test
    void bothGatesRegisterOneTaskOnDedicatedExecutorWithDefaultsAndDelegate() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "reminder.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(CsHandoffReminderScheduler.class).hasBean("csHandoffReminderTaskScheduler");
            var executor = context.getBean("csHandoffReminderTaskScheduler", ThreadPoolTaskScheduler.class);
            assertThat(executor.getPoolSize()).isEqualTo(1);
            assertThat(executor.getThreadNamePrefix()).isEqualTo("cs-handoff-reminder-");
            var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(tasks).hasSize(1);
            var task = (FixedDelayTask) tasks.iterator().next().getTask();
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(2));
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(5));
            var properties = context.getBean(CsHandoffAlertProperties.class);
            assertThat(properties.reminderActive()).isTrue();
            var reminder = properties.reminder();
            assertThat(reminder.policy()).isEqualTo(new CsHandoffReminderPolicy(Duration.ofMinutes(30), 3, Duration.ofDays(3)));
            assertThat(reminder.pageSize()).isEqualTo(100);
            assertThat(reminder.maxPages()).isEqualTo(10);
            assertThat(reminder.lockAtMost()).isEqualTo(Duration.ofMinutes(5));
            verifyNoInteractions(useCase, sharedScheduler);
            task.getRunnable().run();
            verify(useCase).observe();
            verifyNoMoreInteractions(useCase);
            verifyNoInteractions(sharedScheduler);
        });
    }

    @Test
    void configuredValuesBindAndScheduleFollowsThem() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "suppression-window=1h", PREFIX + "reminder.enabled=true",
            PREFIX + "reminder.interval=1h", PREFIX + "reminder.max-count=10", PREFIX + "reminder.give-up-after=11h",
            PREFIX + "reminder.initial-delay=30s", PREFIX + "reminder.fixed-delay=1m",
            PREFIX + "reminder.page-size=1", PREFIX + "reminder.max-pages=50", PREFIX + "reminder.lock-at-most=30m").run(context -> {
                assertThat(context).hasNotFailed();
                var task = (FixedDelayTask) context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().iterator().next().getTask();
                assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofSeconds(30));
                assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(1));
                var reminder = context.getBean(CsHandoffAlertProperties.class).reminder();
                assertThat(reminder.policy()).isEqualTo(new CsHandoffReminderPolicy(Duration.ofHours(1), 10, Duration.ofHours(11)));
                assertThat(reminder.pageSize()).isEqualTo(1);
                assertThat(reminder.maxPages()).isEqualTo(50);
                assertThat(reminder.lockAtMost()).isEqualTo(Duration.ofMinutes(30));
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"reminder.max-count=0", "reminder.max-count=11", "reminder.page-size=0", "reminder.page-size=101", "reminder.max-pages=0",
        "reminder.max-pages=51", "reminder.interval=90s", "reminder.interval=25h", "reminder.interval=0s", "reminder.fixed-delay=0s",
        "reminder.initial-delay=2d", "reminder.lock-at-most=31m", "reminder.give-up-after=59m", "reminder.give-up-after=31d",
        "reminder.give-up-after=119m"})
    void outOfRangeValuesFailStartupEvenWhenOff(String invalid) {
        runner.withPropertyValues(PREFIX + invalid).run(context -> assertThat(context).hasFailed());
    }

    /** 켰을 때만 억제 창과 견준다 — 재알림이 꺼진 환경의 기존 억제 창(예: 1시간) 설정은 그대로 뜬다. */
    @Test
    void intervalShorterThanTheSuppressionWindowFailsOnlyWhenTheReminderIsOn() {
        runner.withPropertyValues(PREFIX + "suppression-window=1h", PREFIX + "reminder.interval=30m")
            .run(context -> assertThat(context).hasNotFailed());
        runner.withPropertyValues(PREFIX + "suppression-window=1h", PREFIX + "reminder.enabled=true", PREFIX + "reminder.interval=30m")
            .run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues(PREFIX + "suppression-window=30m", PREFIX + "reminder.enabled=true", PREFIX + "reminder.interval=30m")
            .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void missingReminderBlockUsesDefaults() {
        var properties = new CsHandoffAlertProperties(true, null, null);
        assertThat(properties.suppressionWindow()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.reminder().enabled()).isFalse();
        assertThat(properties.reminder().interval()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.reminder().maxCount()).isEqualTo(3);
        assertThat(properties.reminder().giveUpAfter()).isEqualTo(Duration.ofDays(3));
        assertThat(properties.reminder().initialDelay()).isEqualTo(Duration.ofMinutes(2));
        assertThat(properties.reminder().fixedDelay()).isEqualTo(Duration.ofMinutes(5));
        assertThatThrownBy(() -> new CsHandoffAlertProperties.Reminder(true, Duration.ofSeconds(90), null, null, null, null, null, null, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {
    }
}
