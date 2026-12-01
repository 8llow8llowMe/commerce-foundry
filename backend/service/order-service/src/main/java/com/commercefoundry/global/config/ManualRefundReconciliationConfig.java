package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.order.adapter.in.scheduler.ManualRefundReconciliationScheduler;
import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundReconciliationUseCase;
import com.commercefoundry.global.properties.ManualRefundReconciliationProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ManualRefundReconciliationProperties.class)
public class ManualRefundReconciliationConfig {

    private static final String ENABLED = "order.manual-refund-reconciliation.enabled";

    @Bean
    @ConditionalOnBooleanProperty(ENABLED)
    public ManualRefundReconciliationScheduler manualRefundReconciliationScheduler(ManualRefundReconciliationUseCase useCase) {
        return new ManualRefundReconciliationScheduler(useCase);
    }

    @Bean(defaultCandidate = false)
    @ConditionalOnBooleanProperty(ENABLED)
    public ThreadPoolTaskScheduler manualRefundReconciliationTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("manual-refund-reconciliation-");
        return scheduler;
    }
}
