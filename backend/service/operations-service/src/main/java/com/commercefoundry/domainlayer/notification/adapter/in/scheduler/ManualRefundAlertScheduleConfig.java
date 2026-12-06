package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import java.util.function.LongSupplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
class ManualRefundAlertScheduleConfig {
    @Bean(defaultCandidate = false)
    LongSupplier manualRefundAlertTicker() {
        return System::nanoTime;
    }

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty("operations.notifications.manual-refund-alert.enabled")
    ThreadPoolTaskScheduler manualRefundAlertTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("manual-refund-alert-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setAwaitTerminationSeconds(15);
        return scheduler;
    }
}
