package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.order.domain.model.ReturnReapplyGrace;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class OrderAutoConfirmationPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OrderAutoConfirmationProperties.class)
    static class Config {
    }

    @Test
    @DisplayName("값이 없으면 기본값(켜짐 · 7일 · 1시간 · 100건 · 10배치 · 재접수 유예 7일 · 상한 폭 30일)으로 뜬다")
    void defaultsAreBounded() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(OrderAutoConfirmationProperties.class);
            assertThat(properties.enabled()).isTrue();
            assertThat(properties.period()).isEqualTo(Duration.ofDays(7));
            assertThat(properties.interval()).isEqualTo(Duration.ofHours(1));
            assertThat(properties.batchSize()).isEqualTo(100);
            assertThat(properties.maxBatchesPerRun()).isEqualTo(10);
            assertThat(properties.returnReapplyGrace()).isEqualTo(Duration.ofDays(7));
            assertThat(properties.returnReapplyCapExtension()).isEqualTo(Duration.ofDays(30));
            assertThat(properties.reapplyGrace()).isEqualTo(new ReturnReapplyGrace(Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(37)));
        });
    }

    @Test
    void acceptsBothPeriodBoundaries() {
        for (String period : new String[]{"1d", "30d"}) {
            runner.withPropertyValues("order.purchase-confirmation.auto.period=" + period)
                .run(context -> assertThat(context).hasNotFailed());
        }
    }

    @Test
    @DisplayName("재접수 유예 · 상한 폭은 1일 · 90일 양 끝을 받고, 상한 M 은 기본 기간 P + 상한 폭이다 (#722)")
    void acceptsReapplyBoundariesAndCapIsPeriodPlusExtension() {
        for (String value : new String[]{"1d", "90d"}) {
            runner.withPropertyValues("order.purchase-confirmation.auto.return-reapply-grace=" + value,
                    "order.purchase-confirmation.auto.return-reapply-cap-extension=" + value)
                .run(context -> assertThat(context).hasNotFailed());
        }
        runner.withPropertyValues("order.purchase-confirmation.auto.period=10d", "order.purchase-confirmation.auto.return-reapply-grace=3d",
                "order.purchase-confirmation.auto.return-reapply-cap-extension=20d")
            .run(context -> assertThat(context.getBean(OrderAutoConfirmationProperties.class).reapplyGrace())
                .isEqualTo(new ReturnReapplyGrace(Duration.ofDays(10), Duration.ofDays(3), Duration.ofDays(30))));
    }

    @ParameterizedTest
    @DisplayName("기간 · 간격 · 배치 · 재접수 유예 · 상한 폭이 범위를 벗어나면 기동하지 않는다")
    @CsvSource({
        "period, 23h, PT23H", "period, 31d, PT744H", "period, -1d, PT-24H",
        "interval, 0s, PT0S", "interval, -1s, PT-1S", "interval, 1ns, PT0.000000001S",
        "batch-size, 0, 0", "batch-size, -1, -1", "batch-size, 101, 101",
        "max-batches-per-run, 0, 0", "max-batches-per-run, -1, -1", "max-batches-per-run, 11, 11",
        "return-reapply-grace, 23h, PT23H", "return-reapply-grace, 91d, PT2184H", "return-reapply-grace, 0s, PT0S",
        "return-reapply-cap-extension, 23h, PT23H", "return-reapply-cap-extension, 91d, PT2184H", "return-reapply-cap-extension, -1d, PT-24H"
    })
    void invalidConfigurationFailsStartup(String key, String value, String received) {
        runner.withPropertyValues("order.purchase-confirmation.auto." + key + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            Throwable cause = context.getStartupFailure();
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            assertThat(cause).isInstanceOf(IllegalArgumentException.class);
        });
    }
}
