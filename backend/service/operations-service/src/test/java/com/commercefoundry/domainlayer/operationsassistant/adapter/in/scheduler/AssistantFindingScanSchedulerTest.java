package com.commercefoundry.domainlayer.operationsassistant.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.commercefoundry.domainlayer.operationsassistant.application.port.in.AssistantFindingScanSchedulerUseCase;
import com.commercefoundry.global.config.AssistantFindingScanConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;

/** 운영 비서 탐지 스캔 게이트 (#224 P1-3) — 꺼져 있으면 스케줄러 · 전용 스레드가 없고, 켜면 전용 1스레드에서 설정 주기로 UseCase 만 부른다. */
class AssistantFindingScanSchedulerTest {

    private final AssistantFindingScanSchedulerUseCase useCase = mock(AssistantFindingScanSchedulerUseCase.class);
    private final TaskScheduler sharedScheduler = mock(TaskScheduler.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(AssistantFindingScanSchedulerUseCase.class, () -> useCase)
        .withBean("taskScheduler", TaskScheduler.class, () -> sharedScheduler)
        .withUserConfiguration(AssistantFindingScanConfig.class, AssistantFindingScanScheduler.class, Scheduling.class);

    @Test
    void absentOrFalseFlagRegistersNothing() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(AssistantFindingScanScheduler.class).doesNotHaveBean("assistantFindingScanTaskScheduler");
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
        });
        runner.withPropertyValues("operations.assistant.findings.scan.enabled=false",
            "operations.assistant.findings.overdue-fulfillment.enabled=true").run(context -> {
                assertThat(context).hasNotFailed().doesNotHaveBean(AssistantFindingScanScheduler.class).doesNotHaveBean("assistantFindingScanTaskScheduler");
                assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
            });
        verifyNoInteractions(useCase, sharedScheduler);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void enabledScanRunsOnItsOwnThreadEveryTenMinutesAfterTwo(CapturedOutput output) {
        runner.withPropertyValues("operations.assistant.findings.scan.enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(AssistantFindingScanScheduler.class).hasBean("assistantFindingScanTaskScheduler");
            var executor = context.getBean("assistantFindingScanTaskScheduler", ThreadPoolTaskScheduler.class);
            assertThat(executor.getPoolSize()).isEqualTo(1);
            assertThat(executor.getThreadNamePrefix()).isEqualTo("assistant-finding-scan-");
            var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(tasks).hasSize(1);
            var task = (FixedDelayTask) tasks.iterator().next().getTask();
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(2));
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(10));
            verifyNoInteractions(useCase, sharedScheduler);

            doThrow(new IllegalStateException("synthetic tick 9007199254740993")).when(useCase).scan();
            task.getRunnable().run();
            verify(useCase).scan();
            verifyNoMoreInteractions(useCase);
            verifyNoInteractions(sharedScheduler);
            // 한 주기의 실패는 고정 문구 한 줄만 남긴다 — 예외 원문 · 주문 아이디 · 스택 트레이스가 없다.
            assertThat(output.getAll()).contains("assistant_finding_scan_tick_failed").doesNotContain("synthetic tick").doesNotContain("9007199254740993")
                .doesNotContain("IllegalStateException");
        });
    }

    @Test
    void scheduledDelaysFollowTheProperties() {
        runner.withPropertyValues("operations.assistant.findings.scan.enabled=true", "operations.assistant.findings.scan.initial-delay=1d",
            "operations.assistant.findings.scan.fixed-delay=30m").run(context -> {
                var task = (FixedDelayTask) context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().iterator().next().getTask();
                assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofDays(1));
                assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofMinutes(30));
            });
    }

    @Test
    void anOutOfRangeSettingStopsTheStartup() {
        runner.withPropertyValues("operations.assistant.findings.overdue-fulfillment.max-pages=21").run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {
    }
}
