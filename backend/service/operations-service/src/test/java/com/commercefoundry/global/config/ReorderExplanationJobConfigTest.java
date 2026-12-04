package com.commercefoundry.global.config;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.domainlayer.job.application.service.processor.JobContextReadProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ReorderExplanationSnapshotClientAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai.ReorderExplanationAiAdapter;
import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationExecutionPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationInputPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobProcessor;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.PlatformTransactionManager;

class ReorderExplanationJobConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(AiPropertiesConfig.class, ReorderExplanationJobConfig.class, JobHandlerProcessor.class)
        .withBean(JobProperties.class, JobFixtures::properties);

    @Test
    void featureIsOffByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(ReorderExplanationJobProcessor.class);
            assertThat(context.getBean(JobHandlerProcessor.class).find(REORDER_EXPLANATION)).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"operations.reorder-explanation.enabled=true", "ai.enabled=true"})
    void bothFlagsAreRequired(String onlyOneFlag) {
        runner.withPropertyValues(onlyOneFlag).run(context -> {
            assertThat(context).doesNotHaveBean(ReorderExplanationJobProcessor.class);
            assertThat(context.getBean(JobHandlerProcessor.class).find(REORDER_EXPLANATION)).isEmpty();
        });
    }

    @Test
    void explicitOpenAiFeatureRegistersTheHandlerWithServiceDefaultLease() {
        enabled().withPropertyValues("ai.provider=anthropic", "ai.features.reorder-explanation.provider=openai").run(context -> {
            assertThat(context).hasSingleBean(ReorderExplanationJobProcessor.class);
            assertThat(context.getBean(ReorderExplanationSnapshotPort.class)).isInstanceOf(ReorderExplanationSnapshotClientAdapter.class);
            assertThat(context.getBean(ReorderExplanationProviderPort.class)).isInstanceOf(ReorderExplanationAiAdapter.class);
            assertThat(context.getBean(JobHandlerProcessor.class).find(REORDER_EXPLANATION)).hasValueSatisfying(registered -> {
                assertThat(registered.handler()).isSameAs(context.getBean(ReorderExplanationJobProcessor.class));
                assertThat(registered.permission()).isEqualTo(AdminPermission.INVENTORY_READ);
                assertThat(registered.options()).isEqualTo(new JobHandlerOptions(Duration.ofMinutes(5), 2, Duration.ofSeconds(75), 1));
            });
        });
    }

    @Test
    void globalOpenAiWithoutExplicitFeatureProviderFailsStartup() {
        enabled().withPropertyValues("ai.provider=openai").run(context ->
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("ai.features.reorder-explanation.provider=openai"));
    }

    @Test
    void explicitAnthropicFeatureFailsStartupEvenWithOpenAiDefault() {
        enabled().withPropertyValues("ai.provider=openai", "ai.features.reorder-explanation.provider=anthropic").run(context ->
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("ai.features.reorder-explanation.provider=openai"));
    }

    private ApplicationContextRunner enabled() {
        return runner.withPropertyValues("operations.reorder-explanation.enabled=true", "ai.enabled=true")
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(AiClient.class, () -> mock(AiClient.class))
            .withBean(ReorderExplanationSnapshotClient.class, () -> mock(ReorderExplanationSnapshotClient.class))
            .withBean(ReorderExplanationInputPort.class, () -> mock(ReorderExplanationInputPort.class))
            .withBean(ReorderExplanationExecutionPort.class, () -> mock(ReorderExplanationExecutionPort.class))
            .withBean(JobContextReadProcessor.class, () -> mock(JobContextReadProcessor.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
    }
}
