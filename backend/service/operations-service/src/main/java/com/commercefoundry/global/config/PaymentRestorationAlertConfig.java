package com.commercefoundry.global.config;

import com.commercefoundry.global.properties.PaymentRestorationAlertProperties;
import java.util.function.LongSupplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 결제 반영 재고 복원 이상 알림 (#808) — 결제 outbox 알림(#477 A3b)과 스레드를 공유하지 않는다. */
@Configuration
@EnableConfigurationProperties(PaymentRestorationAlertProperties.class)
public class PaymentRestorationAlertConfig {
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskExecutor paymentRestorationAlertPushExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(16);
        executor.setThreadNamePrefix("payment-restoration-push-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        executor.setAwaitTerminationSeconds(5);
        return executor;
    }

    @Bean
    public LongSupplier paymentRestorationAlertTicker() {
        return System::nanoTime;
    }

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty("operations.notifications.payment-restoration-alert.enabled")
    public ThreadPoolTaskScheduler paymentRestorationAlertTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("payment-restoration-alert-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
