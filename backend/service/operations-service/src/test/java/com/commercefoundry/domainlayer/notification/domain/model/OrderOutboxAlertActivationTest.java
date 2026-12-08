package com.commercefoundry.domainlayer.notification.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.global.config.OrderOutboxAlertConfig;
import com.commercefoundry.global.properties.OrderOutboxAlertProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class OrderOutboxAlertActivationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(OrderOutboxAlertConfig.class);

    @Test
    void disabledOrReadOnlyDoesNotBindPolicyOrAllocateCollectionResources() {
        runner.run(context -> assertThat(context).doesNotHaveBean(OrderOutboxAlertProperties.class).doesNotHaveBean("orderOutboxAlertTaskScheduler"));
        runner.withPropertyValues(OrderOutboxAlertProperties.ENABLED + "=true")
            .run(context -> assertThat(context).doesNotHaveBean(OrderOutboxAlertProperties.class).doesNotHaveBean("orderOutboxAlertPushExecutor"));
        runner.withPropertyValues(OrderOutboxAlertProperties.COLLECTION_ENABLED + "=true")
            .run(context -> assertThat(context).doesNotHaveBean(OrderOutboxAlertProperties.class).doesNotHaveBean("orderOutboxAlertTicker"));
    }

    @Test
    void collectionWithBothGatesOnRequiresExplicitPolicyValues() {
        runner.withPropertyValues(OrderOutboxAlertProperties.ENABLED + "=true", OrderOutboxAlertProperties.COLLECTION_ENABLED + "=true")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasRootCauseMessage("Missing or invalid order-outbox-alert.threshold");
            });
    }
}
