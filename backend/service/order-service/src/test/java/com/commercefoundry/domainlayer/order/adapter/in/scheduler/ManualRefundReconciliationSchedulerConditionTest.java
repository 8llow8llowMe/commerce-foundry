package com.commercefoundry.domainlayer.order.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundReconciliationUseCase;
import com.commercefoundry.global.config.ManualRefundReconciliationConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ManualRefundReconciliationSchedulerConditionTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(ManualRefundReconciliationUseCase.class, () -> mock(ManualRefundReconciliationUseCase.class))
        .withUserConfiguration(ManualRefundReconciliationConfig.class);

    @Test
    void createsNeitherSchedulerBeanByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(ManualRefundReconciliationScheduler.class);
            assertThat(context).doesNotHaveBean("manualRefundReconciliationTaskScheduler");
        });
    }

    @Test
    void usesDedicatedExecutorOnlyWhenEnabled() {
        runner.withPropertyValues("order.manual-refund-reconciliation.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(ManualRefundReconciliationScheduler.class);
            assertThat(context).hasBean("manualRefundReconciliationTaskScheduler");
        });
    }
}
