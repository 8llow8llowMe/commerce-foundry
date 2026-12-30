package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.config.AiConfigurer;
import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.ai.metering.AiCallInterceptor;
import com.commercefoundry.ai.properties.AiProperties;
import com.commercefoundry.ai.properties.AiProperties.ResolvedFeature;
import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantModelProcessor;
import com.commercefoundry.global.config.AiMeteringReadinessConfig;
import com.commercefoundry.global.properties.AiUsageProperties;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** 배포 yml(application · application-assistant-openai)을 그대로 읽는다. {@code AI_*} 값은 compose 가 넣는 환경변수를 대신한다. 모델은 부르지 않는다. */
class AssistantOpenAiConfigTest {

    private static final String WITHOUT_ASSISTANT = "spring.profiles.active=dev";
    private static final String WITH_ASSISTANT = "spring.profiles.active=dev,assistant-openai";
    private static final String[] COMPLETE = {
        "AI_ENABLED=true", "AI_API_KEY=test", "AI_OPENAI_API_KEY=test", "AI_OPENAI_MODEL=gpt-6.1-terra", "AI_MONTHLY_BUDGET_USD=1"
    };

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(UsageProperties.class, AiPropertiesConfig.class, AiConfigurer.class, AiMeteringReadinessConfig.class, AssistantOpenAiConfig.class)
        .withBean(ObjectMapper.class, () -> JsonMapper.builder().build())
        .withBean(AiCallInterceptor.class, () -> mock(AiCallInterceptor.class));

    @Test
    void withoutTheProfileTheAssistantHasNoModelEvenWhenAiIsEnabled() {
        runner.withPropertyValues(WITHOUT_ASSISTANT).withPropertyValues(COMPLETE).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(AssistantModelProcessor.class);
            assertThat(context.getBean(AiProperties.class).features()).isNotEmpty()
                .allSatisfy((name, feature) -> assertThat(name).doesNotStartWith("assistant-"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"AI_ENABLED=false", "AI_ENABLED="})
    void withTheProfileButAiTurnedOffTheAssistantHasNoModelAndNeedsNoKeys(String disabled) {
        runner.withPropertyValues(WITH_ASSISTANT, disabled, "AI_API_KEY=", "AI_OPENAI_API_KEY=", "AI_OPENAI_MODEL=").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(AssistantModelProcessor.class);
            assertThat(context.getBean(AiClient.class).getClass().getSimpleName()).isEqualTo("DisabledAiClient");
        });
    }

    @Test
    void eachTierUsesItsOwnOpenAiModelAndLeavesOtherFeaturesOnTheirProvider() {
        runner.withPropertyValues(WITH_ASSISTANT).withPropertyValues(COMPLETE).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(AssistantModelProcessor.class);
            var properties = context.getBean(AiProperties.class);
            assertThat(properties.resolve("assistant-classification")).isEqualTo(new ResolvedFeature("gpt-6.1-terra", 512, "medium"));
            assertThat(properties.resolve("assistant-sales-interpretation")).isEqualTo(new ResolvedFeature("gpt-6.1-terra", 512, "medium"));
            assertThat(properties.resolve("assistant-routine")).isEqualTo(new ResolvedFeature("gpt-6.1-terra", 1024, "medium"));
            assertThat(properties.resolve("assistant-important")).isEqualTo(new ResolvedFeature("gpt-6.2-sol", 2048, "high"));
            assertThat(properties.resolve("assistant-financial")).isEqualTo(new ResolvedFeature("gpt-6.3-astra", 2048, "high"));
            assertThat(properties.features().keySet()).allSatisfy(name ->
                assertThat(properties.providerFor(name)).isEqualTo(name.startsWith("assistant-") ? "openai" : "anthropic"));
        });
    }

    /** compose 는 값이 없는 {@code AI_*} 를 빈 문자열로 넣는다 — yml 의 기본값({@code ${AI_OPENAI_MODEL:gpt-6.1-terra}})은 빈 문자열에는 적용되지 않는다. */
    @ParameterizedTest
    @CsvSource({
        "AI_OPENAI_MODEL, ai.openai.model",
        "AI_OPENAI_API_KEY, ai.openai.api-key",
        "AI_API_KEY, ai.api-key",
        "AI_MONTHLY_BUDGET_USD, operations.ai.budget.monthly-usd"
    })
    void blankComposeValueStopsTheStartup(String variable, String property) {
        runner.withPropertyValues(WITH_ASSISTANT).withPropertyValues(COMPLETE).withPropertyValues(variable + "=").run(context ->
            assertThat(context.getStartupFailure()).hasStackTraceContaining(property));
    }

    @Test
    void anUnsetModelVariableFallsBackToTheClassificationModel() {
        var withoutModel = List.of(COMPLETE).stream().filter(value -> !value.startsWith("AI_OPENAI_MODEL")).toArray(String[]::new);
        runner.withPropertyValues(WITH_ASSISTANT).withPropertyValues(withoutModel).run(context -> {
            assertThat(context).hasSingleBean(AssistantModelProcessor.class);
            assertThat(context.getBean(AiProperties.class).openai().model()).isEqualTo("gpt-6.1-terra");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"assistant-classification", "assistant-sales-interpretation", "assistant-routine", "assistant-important", "assistant-financial"})
    void aTierMovedToAnotherProviderStopsTheStartup(String feature) {
        runner.withPropertyValues(WITH_ASSISTANT).withPropertyValues(COMPLETE).withPropertyValues("ai.features." + feature + ".provider=anthropic").run(context ->
            assertThat(context.getStartupFailure()).hasStackTraceContaining("OpenAI provider required for ai.features." + feature));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AiUsageProperties.class)
    static class UsageProperties {
    }
}
