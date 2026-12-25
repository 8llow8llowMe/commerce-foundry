package com.commercefoundry.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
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

    @Test
    @DisplayName("종료 — 웹 서버가 멈추는 동안 접수하고, 실행 중 · 대기 중 작업을 Redis 연결이 멈추기 전에 마친 뒤 접수를 막는다")
    void drainsBeforeRedisStops() {
        AtomicBoolean redisRunning = new AtomicBoolean();
        AtomicInteger withRedis = new AtomicInteger();
        AtomicInteger withoutRedis = new AtomicInteger();
        Runnable delivery = () -> {
            pause(Duration.ofMillis(50));
            (redisRunning.get() ? withRedis : withoutRedis).incrementAndGet();
        };
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.register(CustomerPasswordResetExecutorConfig.class);
        // LettuceConnectionFactory 의 기본 단계(0)와 WebServerStartStopLifecycle 의 단계다
        context.registerBean("redis", SmartLifecycle.class, () -> new Phased(0, () -> redisRunning.set(true), () -> redisRunning.set(false)));
        context.registerBean("web", SmartLifecycle.class, () -> new Phased(SmartLifecycle.DEFAULT_PHASE - 2048, () -> {
        }, () -> context.getBean("customerPasswordResetExecutor", ThreadPoolTaskExecutor.class).execute(delivery)));
        context.refresh();
        ThreadPoolTaskExecutor executor = context.getBean("customerPasswordResetExecutor", ThreadPoolTaskExecutor.class);
        int queued = CustomerPasswordResetExecutorConfig.THREADS * 3;
        for (int i = 0; i < queued; i++) {
            executor.execute(delivery);
        }

        context.close();

        assertThat(withRedis).hasValue(queued + 1);
        assertThat(withoutRedis).hasValue(0);
        assertThat(redisRunning).isFalse();
        assertThatThrownBy(() -> executor.execute(delivery)).isInstanceOf(TaskRejectedException.class);
    }

    @Test
    @DisplayName("컨텍스트를 일시 정지했다가 다시 시작해도 실행기는 계속 접수한다")
    void survivesContextPause() throws InterruptedException {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(CustomerPasswordResetExecutorConfig.class)) {
            context.pause();
            context.restart();
            CountDownLatch done = new CountDownLatch(1);
            context.getBean("customerPasswordResetExecutor", ThreadPoolTaskExecutor.class).execute(done::countDown);

            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class Phased implements SmartLifecycle {

        private final int phase;
        private final Runnable onStart;
        private final Runnable onStop;
        private volatile boolean running;

        private Phased(int phase, Runnable onStart, Runnable onStop) {
            this.phase = phase;
            this.onStart = onStart;
            this.onStop = onStop;
        }

        @Override
        public void start() {
            onStart.run();
            running = true;
        }

        @Override
        public void stop() {
            onStop.run();
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public int getPhase() {
            return phase;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
