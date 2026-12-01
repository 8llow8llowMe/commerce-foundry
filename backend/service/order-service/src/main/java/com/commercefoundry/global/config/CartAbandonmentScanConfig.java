package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.cart.adapter.in.scheduler.CartAbandonmentScanScheduler;
import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentScanSchedulerUseCase;
import com.commercefoundry.domainlayer.cart.application.service.CartAbandonmentScanSchedulerFacade;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.global.properties.CartAbandonmentScanProperties;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty("order.cart-abandonment-scan.enabled")
@EnableConfigurationProperties(CartAbandonmentScanProperties.class)
public class CartAbandonmentScanConfig {

    @Bean
    public CartAbandonmentScanSchedulerFacade cartAbandonmentScanFacade(
        CartAbandonmentProcessor processor, CartAbandonmentScanProperties properties, Clock clock
    ) {
        return new CartAbandonmentScanSchedulerFacade(processor, properties, clock);
    }

    @Bean
    public CartAbandonmentScanScheduler cartAbandonmentScanScheduler(CartAbandonmentScanSchedulerUseCase useCase) {
        return new CartAbandonmentScanScheduler(useCase);
    }

    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler cartAbandonmentTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("cart-abandonment-scan-");
        return scheduler;
    }
}
