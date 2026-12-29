package com.commercefoundry.global.config;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 고객 비밀번호 재설정 링크의 회원 조회 · 메일 발송 전용 스레드 (#1879). {@code @Async} 를 쓰지 않는다 — Facade 가 직접 넣어 거절을 처리한다.
 * {@code defaultCandidate = false} 라 {@code @Qualifier} 로만 받는다 — 일반 빈으로 두면 Boot 가 {@code applicationTaskExecutor} 를 만들지 않는다
 * ({@code architecture-guide.md} §10 과 같은 이유).
 */
@Configuration
public class CustomerPasswordResetExecutorConfig {

    static final int THREADS = 4;
    static final int QUEUE_CAPACITY = 200;
    /** 종료할 때 남은 작업을 기다리는 시간. 웹 서버의 graceful 종료(단계당 최대 30초)와 더해도 compose 의 {@code stop_grace_period}(40초) 안이어야 한다. */
    static final int SHUTDOWN_WAIT_SECONDS = 5;

    /**
     * 스레드 수는 DB 커넥션 풀 · SMTP 동시 접속을 넘보지 않게 작게 묶고, 큐가 차면 거절한다(TaskRejectedException) — 부르는 스레드가 대신 실행하면
     * 응답 시간으로 가입 여부가 드러나므로 {@code CallerRunsPolicy} 를 쓰지 않는다.
     *
     * <p>종료가 시작돼도 웹 서버가 받던 요청을 마칠 때까지 접수한다. 접수를 막고 기다리는 일은 {@link DeliveryShutdown} 이 한다 —
     * {@code waitForTasksToCompleteOnShutdown} 은 빈을 없앨 때 기다리는데, 그때는 Redis 연결이 이미 멈춰 남은 작업이 모두 실패한다.
     */
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor customerPasswordResetExecutor() {
        return mailExecutor(THREADS, QUEUE_CAPACITY, "customer-password-reset-");
    }

    static ThreadPoolTaskExecutor mailExecutor(int threads, int queueCapacity, String threadNamePrefix) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(queueCapacity);
        executor.setAllowCoreThreadTimeOut(true);
        executor.setThreadNamePrefix(threadNamePrefix);
        executor.setDaemon(true);
        executor.setAcceptTasksAfterContextClose(true);
        return executor;
    }

    @Bean(defaultCandidate = false)
    public SmartLifecycle customerPasswordResetExecutorShutdown(@Qualifier("customerPasswordResetExecutor") ThreadPoolTaskExecutor executor) {
        return new DeliveryShutdown(executor);
    }

    /**
     * 종료 순서 — 웹 서버가 멈춘 뒤, Redis 연결({@code LettuceConnectionFactory}, 단계 0)이 멈추기 전에 접수를 막고 {@link #SHUTDOWN_WAIT_SECONDS} 까지 기다린다.
     * 단계 번호가 큰 빈부터 멈춘다. 다 못 보낸 요청은 버린다 — 고객이 다시 요청하면 된다.
     */
    @Slf4j
    @RequiredArgsConstructor
    static final class DeliveryShutdown implements SmartLifecycle {

        /** Redis(0)보다 크고 웹 서버(Integer.MAX_VALUE - 2048)보다 작다. */
        static final int PHASE = 1000;

        private final ThreadPoolTaskExecutor executor;
        private final int shutdownWaitSeconds;
        private volatile boolean running;

        DeliveryShutdown(ThreadPoolTaskExecutor executor) {
            this(executor, SHUTDOWN_WAIT_SECONDS);
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            running = false;
            ThreadPoolExecutor pool = executor.getThreadPoolExecutor();
            pool.shutdown();
            try {
                if (pool.awaitTermination(shutdownWaitSeconds, TimeUnit.SECONDS)) {
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            int active = pool.getActiveCount();
            int queued = pool.shutdownNow().size();
            log.warn("auth mail delivery stopped before finishing: pool={}, active={}, queued={}", executor.getThreadNamePrefix(), active, queued);
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        /** 멈춘 실행기는 다시 시작하지 못한다. 컨텍스트의 일시 정지(시험 컨텍스트 캐시 등)에서는 멈추지 않는다. */
        @Override
        public boolean isPauseable() {
            return false;
        }

        @Override
        public int getPhase() {
            return PHASE;
        }
    }
}
