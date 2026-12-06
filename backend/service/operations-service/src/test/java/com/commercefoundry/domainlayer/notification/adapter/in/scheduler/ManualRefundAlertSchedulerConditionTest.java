package com.commercefoundry.domainlayer.notification.adapter.in.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.commercefoundry.domainlayer.notification.application.port.in.ManualRefundAlertUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ManualRefundAlertSchedulerConditionTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(ManualRefundAlertScheduler.class, ManualRefundAlertScheduleConfig.class)
        .withBean(ManualRefundAlertUseCase.class, () -> mock(ManualRefundAlertUseCase.class));

    @Test
    void manualRefundCollectorAndItsSchedulerAreAbsentByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(ManualRefundAlertScheduler.class);
            assertThat(context.containsBean("manualRefundAlertTaskScheduler")).isFalse();
        });
    }

    @Test
    void dedicatedFlagEnablesTheCollectorAndDelegatesToTheUseCase() {
        runner.withPropertyValues("operations.notifications.manual-refund-alert.enabled=true").run(context -> {
            assertThat(context).hasSingleBean(ManualRefundAlertScheduler.class);
            assertThat(context.containsBean("manualRefundAlertTaskScheduler")).isTrue();
            context.getBean(ManualRefundAlertScheduler.class).observe();
            verify(context.getBean(ManualRefundAlertUseCase.class)).observe();
        });
    }
}
