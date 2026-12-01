package com.commercefoundry.domainlayer.cart.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.cart.application.port.in.CartAbandonmentScanSchedulerUseCase;
import com.commercefoundry.domainlayer.cart.application.service.processor.CartAbandonmentProcessor;
import com.commercefoundry.global.config.CartAbandonmentScanConfig;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

class CartAbandonmentScanSchedulerConditionTest {

    private static final String ENABLED = "order.cart-abandonment-scan.enabled=true";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(CartAbandonmentProcessor.class, () -> mock(CartAbandonmentProcessor.class))
        .withBean(Clock.class, Clock::systemUTC)
        .withUserConfiguration(CartAbandonmentScanConfig.class, SchedulingConfig.class);

    @Test
    void doesNotRegisterSchedulerOrExecutorByDefaultOrWhenOff() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(CartAbandonmentScanScheduler.class);
            assertThat(context).doesNotHaveBean(CartAbandonmentScanSchedulerUseCase.class);
            assertThat(context).doesNotHaveBean("cartAbandonmentTaskScheduler");
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
        });
        runner.withPropertyValues("order.cart-abandonment-scan.enabled=false").run(context ->
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty()
        );
    }

    @Test
    void registersOneDedicatedTaskWhenExplicitlyEnabledWithAFence() {
        runner.withPropertyValues(ENABLED, "order.cart-abandonment-scan.eligible-from=2026-11-01T00:00:00Z").run(context -> {
            assertThat(context).hasSingleBean(CartAbandonmentScanScheduler.class);
            assertThat(context).hasBean("cartAbandonmentTaskScheduler");
            assertThat(context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).hasSize(1);
        });
    }

    @Test
    void requiresAFenceBeforeEnabling() {
        runner.withPropertyValues(ENABLED).run(context ->
            assertThat(context).hasFailed().getFailure().hasRootCauseMessage(
                "cart abandonment eligible-from must be explicit and have microsecond precision"
            )
        );
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class SchedulingConfig {
    }
}
