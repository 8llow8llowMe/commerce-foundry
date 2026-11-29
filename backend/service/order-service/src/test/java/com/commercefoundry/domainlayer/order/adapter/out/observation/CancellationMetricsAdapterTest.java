package com.commercefoundry.domainlayer.order.adapter.out.observation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class CancellationMetricsAdapterTest {

    private static double count(MeterRegistry registry, String scope) {
        return registry.get(CancellationMetricsAdapter.UNSETTLED).tag(CancellationMetricsAdapter.SCOPE_TAG, scope).counter().count();
    }

    @Test
    void registersBothScopesAtZeroOnStartupThenCountsByScope() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("meterRegistry", registry);

        CancellationMetricsAdapter adapter = new CancellationMetricsAdapter(beans.getBeanProvider(MeterRegistry.class));

        assertThat(count(registry, "partial")).isZero();
        assertThat(count(registry, "full")).isZero();

        adapter.recordUnsettledCancellation(true);
        adapter.recordUnsettledCancellation(true);
        adapter.recordUnsettledCancellation(false);

        assertThat(count(registry, "partial")).isEqualTo(2.0);
        assertThat(count(registry, "full")).isEqualTo(1.0);
    }

    @Test
    void doesNothingWithoutRegistry() {
        CancellationMetricsAdapter adapter = new CancellationMetricsAdapter(new StaticListableBeanFactory().getBeanProvider(MeterRegistry.class));

        assertThatCode(() -> adapter.recordUnsettledCancellation(true)).doesNotThrowAnyException();
    }
}
