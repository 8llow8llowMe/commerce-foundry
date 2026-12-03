package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.FaqDecisionAiAdapter.Decision;
import com.commercefoundry.global.config.SupportAiFaqConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class FaqDecisionAiAdapterTest {
    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(5), Duration.ofMillis(500), 64);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final ApplicationContextRunner configured = new ApplicationContextRunner()
        .withUserConfiguration(SupportAiFaqConfig.class)
        .withPropertyValues("ai.enabled=false", "ai.max-retries=0", "ai.features.support-faq.prompt-version=1", "ai.features.support-faq.max-tokens=64");

    @Test
    void unselectedFeatureDoesNotInstallAiConfiguration() {
        configured.run(context -> assertThat(context).doesNotHaveBean(AiClient.class));
    }

    @Test
    void syntheticModelUsesOnlySingleDispatchAndSeesStructuredPublishedTitle() {
        configured.withPropertyValues("support.ai.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            var client = mock(AiClient.class);
            var adapter = new FaqDecisionAiAdapter(client, context.getBean(PromptTemplates.class), JSON);
            when(client.completeSingleDispatch(any(), eq(Decision.class), any(), eq(LIMITS)))
                .thenReturn(new AiStructuredResult<>(new Decision(true), "synthetic-model", AiUsage.ZERO, "end_turn", "synthetic-call"));

            assertThat(adapter.permitsAnswer(71, 25, "Title with \"quotes\"")).isTrue();
            var request = ArgumentCaptor.forClass(AiRequest.class);
            verify(client).completeSingleDispatch(request.capture(), eq(Decision.class), any(), eq(LIMITS));
            verifyNoMoreInteractions(client);
            assertThat(request.getValue().feature()).isEqualTo("support-faq");
            assertThat(request.getValue().promptVersion()).isEqualTo(1);
            assertThat(request.getValue().callerRef()).isEqualTo("conversation:71:25");
            assertThat(request.getValue().prompt()).contains("{\"title\":\"Title with \\\"quotes\\\"\"}");
            assertThat(request.getValue().system()).contains("판단할 데이터").doesNotContain("Title with");
        });
    }

    @Test
    void disabledCoreFailsBeforeExternalDispatch() {
        configured.withPropertyValues("support.ai.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            var adapter = new FaqDecisionAiAdapter(context.getBean(AiClient.class), context.getBean(PromptTemplates.class), JSON);
            assertThatExceptionOfType(AiException.class).isThrownBy(() -> adapter.permitsAnswer(71, 25, "Size?"))
                .satisfies(error -> assertThat(error.reason()).isEqualTo(AiException.Reason.DISABLED));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ai.max-retries=1", "ai.allow-unmetered=true", "ai.refusal-fallback=true", "ai.features.support-faq.max-tokens=65"})
    void disallowedOptionsFailStartup(String override) {
        configured.withPropertyValues("support.ai.enabled=true", override).run(context ->
            assertThat(context).hasFailed());
    }
}
