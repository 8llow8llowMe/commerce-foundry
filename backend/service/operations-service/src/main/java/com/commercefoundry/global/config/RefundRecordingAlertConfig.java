package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.RefundRecordingAlertProperties;
import java.util.function.LongSupplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 환불 기록 연속 실패 이상 알림 (#727) — 다른 이상 알림(#477 A3b · #808)과 스레드를 공유하지 않는다. */
@Configuration
@EnableConfigurationProperties(RefundRecordingAlertProperties.class)
public class RefundRecordingAlertConfig {

    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor refundRecordingAlertPushExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("refund-recording-push-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }

    @Bean
    public LongSupplier refundRecordingAlertTicker() {
        return System::nanoTime;
    }

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty("operations.notifications.refund-recording-alert.enabled")
    public ThreadPoolTaskScheduler refundRecordingAlertTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("refund-recording-alert-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
