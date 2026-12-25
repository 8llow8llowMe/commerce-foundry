package com.commercefoundry.global.config;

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

    /**
     * 스레드 수는 DB 커넥션 풀 · SMTP 동시 접속을 넘보지 않게 작게 묶고, 큐가 차면 거절한다(TaskRejectedException) — 부르는 스레드가 대신 실행하면
     * 응답 시간으로 가입 여부가 드러나므로 {@code CallerRunsPolicy} 를 쓰지 않는다. 종료할 때는 짧게 기다리고 남은 요청은 버린다 — 고객이 다시 요청하면 된다.
     */
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor customerPasswordResetExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(THREADS);
        executor.setMaxPoolSize(THREADS);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setAllowCoreThreadTimeOut(true);
        executor.setThreadNamePrefix("customer-password-reset-");
        executor.setDaemon(true);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }
}
