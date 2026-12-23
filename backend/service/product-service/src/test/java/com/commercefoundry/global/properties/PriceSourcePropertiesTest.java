package com.commercefoundry.global.properties;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.global.config.ProductServicePropertiesConfig;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class PriceSourcePropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(ProductServicePropertiesConfig.class)
        // 미설정 바인딩을 검증할 수 있게 서비스의 나머지 필수 설정만 합성 값으로 제공한다.
        .withPropertyValues("security.internal.service-id=product-service", "security.internal.secret=" + temporarySecret(),
            "snowflake.datacenter-id=1", "snowflake.worker-id=1", "product-draft.ttl=7d", "stock.reservation.ttl=30m", "stock.reservation.expiry-sweep.initial-delay=60s",
            "stock.reservation.expiry-sweep.fixed-delay=60s", "stock.reservation.expiry-sweep.batch-size=100",
            "stock.reservation.expiry-sweep.max-batches-per-run=10", "stock.reservation.expiry-sweep.event-grace=2m",
            "stock.alert.velocity-threshold.max-snapshot-age=6h", "product-detail-image-migration.confirm-budget=60s");

    @Test
    void actualServiceRegistrationDefaultsToLegacyAndBackfillOffWhenAbsentOrNull() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(PriceSourceProperties.class);
            assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
            assertThat(context.getBean(PriceBackfillProperties.class).mode()).isEqualTo(PriceBackfillProperties.Mode.OFF);
        });
        var properties = new HashMap<String, Object>();
        properties.put("price-source.mode", null);
        properties.put("price-backfill.mode", null);
        runner.withInitializer(context -> context.getEnvironment().getPropertySources()
            .addFirst(new MapPropertySource("nullable-price-source", properties))).run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
                assertThat(context.getBean(PriceBackfillProperties.class).mode()).isEqualTo(PriceBackfillProperties.Mode.OFF);
            });
        assertThat(new PriceSourceProperties(null).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"LEGACY", ""})
    void explicitLegacyAndEmptyEnvironmentValueStart(String value) {
        runner.withPropertyValues("price-source.mode=" + value).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
        });
    }

    @Test
    void serviceYamlDefaultsToLegacyAndBackfillOff() {
        withServiceConfiguration(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getEnvironment().getProperty("price-source.mode")).isEqualTo("LEGACY");
            assertThat(context.getEnvironment().getProperty("price-backfill.mode")).isEqualTo("OFF");
            assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
            assertThat(context.getBean(PriceBackfillProperties.class).mode()).isEqualTo(PriceBackfillProperties.Mode.OFF);
        });
    }

    @ParameterizedTest
    @EnumSource(PriceBackfillProperties.Mode.class)
    void legacyAcceptsExistingBackfillModes(PriceBackfillProperties.Mode mode) {
        withServiceConfiguration(Map.of("PRICE_SOURCE_MODE", "LEGACY", "PRICE_BACKFILL_MODE", mode.name())).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.LEGACY);
            assertThat(context.getBean(PriceBackfillProperties.class).mode()).isEqualTo(mode);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"OFF", ""})
    void priceBookStartsWithExplicitOrDefaultBackfillOff(String value) {
        var environment = value.isEmpty() ? Map.<String, Object>of("PRICE_SOURCE_MODE", "PRICE_BOOK")
            : Map.<String, Object>of("PRICE_SOURCE_MODE", "PRICE_BOOK", "PRICE_BACKFILL_MODE", value);
        withServiceConfiguration(environment).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(PriceSourceProperties.class).mode()).isEqualTo(PriceSourceProperties.Mode.PRICE_BOOK);
            assertThat(context.getBean(PriceBackfillProperties.class).mode()).isEqualTo(PriceBackfillProperties.Mode.OFF);
        });
    }

    @ParameterizedTest
    @EnumSource(value = PriceBackfillProperties.Mode.class, names = {"DRY_RUN", "APPLY"})
    void priceBookRejectsBackfillDuringContextInitialization(PriceBackfillProperties.Mode mode) {
        withServiceConfiguration(Map.of("PRICE_SOURCE_MODE", "PRICE_BOOK", "PRICE_BACKFILL_MODE", mode.name())).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                .hasRootCauseMessage("price-source.mode=PRICE_BOOK 는 price-backfill.mode=OFF 에서만 허용합니다");
        });
    }

    @Test
    void unknownPriceSourceStillFailsDuringBinding() {
        runner.withPropertyValues("price-source.mode=INVALID_MODE").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("ConfigurationPropertiesBindException")
                .hasStackTraceContaining("price-source");
        });
    }

    @Test
    void unknownBackfillModeFailsDuringBinding() {
        withServiceConfiguration(Map.of("PRICE_BACKFILL_MODE", "INVALID_MODE")).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("ConfigurationPropertiesBindException")
                .hasStackTraceContaining("price-backfill.mode");
        });
    }

    @Test
    void priceBookBindsAsValueSoWriterModeBranchCanBeTested() {
        assertThat(new PriceSourceProperties(PriceSourceProperties.Mode.PRICE_BOOK).mode())
            .isEqualTo(PriceSourceProperties.Mode.PRICE_BOOK);
    }

    private ApplicationContextRunner withServiceConfiguration(Map<String, Object> environment) {
        return runner.withPropertyValues("spring.config.location=classpath:/application.yml").withInitializer(context -> {
            var sources = context.getEnvironment().getPropertySources();
            String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            sources.replace(name, new SystemEnvironmentPropertySource(name, environment));
            new ConfigDataApplicationContextInitializer().initialize(context);
        });
    }

    private static String temporarySecret() {
        var bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
