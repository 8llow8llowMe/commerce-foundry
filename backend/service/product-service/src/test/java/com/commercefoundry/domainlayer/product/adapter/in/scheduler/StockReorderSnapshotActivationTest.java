package com.commercefoundry.domainlayer.product.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.product.application.info.StockReorderInfo;
import com.commercefoundry.domainlayer.product.application.port.in.StockReorderSnapshotUseCase;
import com.commercefoundry.domainlayer.product.domain.model.StockReorderPolicy;
import com.commercefoundry.global.config.StockReorderConfig;
import com.commercefoundry.global.properties.StockReorderProperties;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;

/** 재주문 추천 정기 재계산(#229 ②) 게이트 — 닫힌 기본값, 켜면 전용 1스레드 스케줄러에 하나만 등록, 설정 범위 검증. */
class StockReorderSnapshotActivationTest {

    private static final String[] VALUES = {
        "stock.reorder.initial-delay=5m", "stock.reorder.fixed-delay=1h", "stock.reorder.stale-after=3h", "stock.reorder.sales-window-days=28",
        "stock.reorder.safety-days=7", "stock.reorder.cover-days=14", "stock.reorder.low-sample-quantity=5"
    };

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {
    }

    private final StockReorderSnapshotUseCase useCase = mock(StockReorderSnapshotUseCase.class);
    private final TaskScheduler sharedScheduler = mock(TaskScheduler.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(StockReorderSnapshotUseCase.class, () -> useCase)
        .withBean("taskScheduler", TaskScheduler.class, () -> sharedScheduler)
        .withUserConfiguration(StockReorderConfig.class, StockReorderSnapshotScheduler.class, Scheduling.class)
        .withPropertyValues(VALUES);

    @Test
    void absentFlagRegistersNothingAndNeverRuns() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(StockReorderSnapshotScheduler.class).doesNotHaveBean("stockReorderTaskScheduler");
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
            assertThat(context.getBean(StockReorderProperties.class).enabled()).isFalse();
            verifyNoInteractions(useCase, sharedScheduler);
        });
    }

    @Test
    void enabledRegistersOneTaskOnDedicatedExecutorAndDelegatesWithConfiguredSettings() {
        when(useCase.recalculate(any())).thenReturn(new StockReorderInfo.Recalculation(Instant.EPOCH, true, 0, StockReorderInfo.SkipReason.NONE));
        runner.withPropertyValues(StockReorderProperties.ENABLED + "=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(StockReorderSnapshotScheduler.class).hasBean("stockReorderTaskScheduler");
            var executor = context.getBean("stockReorderTaskScheduler", ThreadPoolTaskScheduler.class);
            assertThat(executor.getPoolSize()).isEqualTo(1);
            var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(tasks).hasSize(1);
            var task = (FixedDelayTask) tasks.iterator().next().getTask();
            assertThat(task.getInitialDelayDuration()).isEqualTo(Duration.ofMinutes(5));
            assertThat(task.getIntervalDuration()).isEqualTo(Duration.ofHours(1));
            verifyNoInteractions(useCase, sharedScheduler);

            task.getRunnable().run();
            verify(useCase).recalculate(new StockReorderPolicy.Settings(28, null, 7, 14, 5));
            verifyNoInteractions(sharedScheduler);
        });
    }

    @Test
    void failureIsSwallowedSoTheScheduleKeepsRunning() {
        when(useCase.recalculate(any())).thenThrow(new IllegalStateException("boom"));
        runner.withPropertyValues(StockReorderProperties.ENABLED + "=true").run(context -> {
            var task = (FixedDelayTask) context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks().iterator().next().getTask();
            task.getRunnable().run();
            verify(useCase).recalculate(any());
        });
    }

    @Test
    void outOfRangeValuesFailStartupEvenWhenDisabled() {
        runner.withPropertyValues("stock.reorder.sales-window-days=7").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("stock.reorder.default-lead-time-days=0").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("stock.reorder.fixed-delay=0s").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("stock.reorder.default-lead-time-days=10").run(context ->
            assertThat(context.getBean(StockReorderProperties.class).settings().defaultLeadTimeDays()).isEqualTo(10));
    }
}
