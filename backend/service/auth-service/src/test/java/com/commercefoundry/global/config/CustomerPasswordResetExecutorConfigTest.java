package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class CustomerPasswordResetExecutorConfigTest {

    @Test
    @DisplayName("스레드와 큐가 다 차면 부르는 스레드에서 돌리지 않고 거절한다")
    void boundedAndRejecting() {
        ThreadPoolTaskExecutor executor = new CustomerPasswordResetExecutorConfig().customerPasswordResetExecutor();
        executor.initialize();
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < CustomerPasswordResetExecutorConfig.THREADS + CustomerPasswordResetExecutorConfig.QUEUE_CAPACITY; i++) {
                executor.execute(() -> await(release));
            }

            assertThatThrownBy(() -> executor.execute(() -> await(release))).isInstanceOf(TaskRejectedException.class);
            assertThat(executor.getPoolSize()).isEqualTo(CustomerPasswordResetExecutorConfig.THREADS);
        } finally {
            release.countDown();
            executor.shutdown();
        }
    }

    @Test
    @DisplayName("Boot 의 applicationTaskExecutor 를 밀어내지 않는다")
    void keepsApplicationTaskExecutor() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(TaskExecutionAutoConfiguration.class))
            .withUserConfiguration(CustomerPasswordResetExecutorConfig.class)
            .run(context -> assertThat(context).hasNotFailed().hasBean("applicationTaskExecutor").hasBean("customerPasswordResetExecutor"));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
