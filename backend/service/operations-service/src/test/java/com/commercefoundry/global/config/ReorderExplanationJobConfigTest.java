package com.commercefoundry.global.config;

import static com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess.REORDER_EXPLANATION;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.config.AiConfigurer;
import com.commercefoundry.ai.config.AiPropertiesConfig;
import com.commercefoundry.ai.metering.AiCallContext;
import com.commercefoundry.ai.metering.AiCallHandle;
import com.commercefoundry.ai.metering.AiCallInterceptor;
import com.commercefoundry.ai.metering.AiCallOutcome;
import com.commercefoundry.ai.properties.AiProperties;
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
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.service.processor.ReorderExplanationJobProcessor;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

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
    void deploymentPlaceholdersRouteReorderExplanationToOneStructuredOpenAiPost() throws Exception {
        String openAiKey = "synthetic-openai-auth";
        String openAiModel = "synthetic-openai-model";
        String explanation = "최근 판매가 이전보다 늘었습니다.";
        var json = JsonMapper.builder().build();
        var meter = mock(AiCallInterceptor.class);
        var handle = new AiCallHandle() {};
        when(meter.before(any(AiCallContext.class))).thenReturn(handle);

        var server = new WireMockServer(wireMockConfig().bindAddress("127.0.0.1").dynamicPort());
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.port();
            String openAiUrl = baseUrl + "/openai";
            String anthropicUrl = baseUrl + "/anthropic";
            String responsesPath = "/openai/responses";
            server.stubFor(post(urlEqualTo(responsesPath)).willReturn(aResponse().withHeader("Content-Type", "application/json").withBody("""
                {"id":"resp_stub","object":"response","model":"%s","status":"completed",
                 "output":[{"id":"msg_stub","type":"message","role":"assistant","status":"completed",
                 "content":[{"type":"output_text","text":"{\\"explanation\\":\\"%s\\"}","annotations":[]}]}],
                 "usage":{"input_tokens":12,"output_tokens":5}}
                """.formatted(openAiModel, explanation))));

            var environment = new MockEnvironment()
                .withProperty("ai.base-url", anthropicUrl)
                .withProperty("ai.default-model", "synthetic-anthropic-model")
                .withProperty("ai.allow-insecure-loopback", "true")
                .withProperty("operations.reorder-explanation.enabled", "true")
                .withProperty("ai.features.reorder-explanation.provider", "openai");
            environment.setActiveProfiles("test");
            // MapPropertySource forces uppercase names through the actual YAML placeholders.
            environment.getPropertySources().addFirst(new MapPropertySource("operations-deployment-test", Map.of(
                "AI_ENABLED", "true", "AI_PROVIDER", "anthropic", "AI_API_KEY", "synthetic-anthropic-auth",
                "AI_OPENAI_API_KEY", openAiKey, "AI_OPENAI_BASE_URL", openAiUrl, "AI_OPENAI_MODEL", openAiModel
            )));
            for (var source : new YamlPropertySourceLoader().load("operations-yml", new ClassPathResource("application.yml"))) {
                environment.getPropertySources().addLast(source);
            }

            withJobDependencies().withUserConfiguration(AiConfigurer.class)
                .withInitializer(context -> context.setEnvironment(environment))
                .withBean(AiCallInterceptor.class, () -> meter)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var ai = context.getBean(AiProperties.class);
                    assertThat(ai.provider()).isEqualTo("anthropic");
                    assertThat(ai.baseUrl()).isEqualTo(anthropicUrl);
                    assertThat(ai.openai().baseUrl()).isEqualTo(openAiUrl);
                    var facts = new Facts(30, 14, 12, 5, 3, 2, 4, null, List.of());
                    String result = context.getBean(ReorderExplanationProviderPort.class).generate(facts);
                    assertThat(json.readTree(result)).isEqualTo(json.readTree("""
                        {"explanation":"%s"}
                        """.formatted(explanation)));
                });

            assertThat(server.getAllServeEvents()).singleElement().satisfies(event -> {
                var request = event.getRequest();
                assertThat(request.getMethod()).isEqualTo(RequestMethod.POST);
                assertThat(request.getUrl()).isEqualTo(responsesPath);
                assertThat(request.getHeader("Authorization")).isEqualTo("Bearer " + openAiKey);
                var body = json.readTree(request.getBodyAsString());
                assertThat(body.path("model").asText()).isEqualTo(openAiModel);
                assertThat(body.path("store")).isEqualTo(json.readTree("false"));
                assertThat(body.path("max_output_tokens").intValue()).isEqualTo(160);
                var format = body.at("/text/format");
                assertThat(format.path("type").asText()).isEqualTo("json_schema");
                assertThat(format.path("strict")).isEqualTo(json.readTree("true"));
                var schema = format.path("schema");
                assertThat(schema.path("additionalProperties")).isEqualTo(json.readTree("false"));
                assertThat(schema.path("required")).isEqualTo(json.readTree("[\"explanation\"]"));
                assertThat(schema.path("properties").size()).isOne();
                assertThat(schema.at("/properties/explanation/type").asText()).isEqualTo("string");
            });

            var call = ArgumentCaptor.forClass(AiCallContext.class);
            var outcome = ArgumentCaptor.forClass(AiCallOutcome.class);
            var metering = inOrder(meter);
            metering.verify(meter).before(call.capture());
            metering.verify(meter).after(same(handle), outcome.capture());
            verifyNoMoreInteractions(meter);
            assertThat(call.getValue().feature()).isEqualTo("reorder-explanation");
            assertThat(call.getValue().provider()).isEqualTo("openai");
            assertThat(call.getValue().requestedModel()).isEqualTo(openAiModel);
            assertThat(call.getValue().maxTokens()).isEqualTo(160);
            assertThat(call.getValue().structured()).isTrue();
            assertThat(outcome.getValue().status()).isEqualTo(AiCallOutcome.Status.COMPLETED);
            assertThat(outcome.getValue().model()).isEqualTo(openAiModel);
        } finally {
            server.stop();
        }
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
        return withJobDependencies().withPropertyValues("operations.reorder-explanation.enabled=true", "ai.enabled=true")
            .withBean(AiClient.class, () -> mock(AiClient.class));
    }

    private ApplicationContextRunner withJobDependencies() {
        return runner.withBean(Clock.class, Clock::systemUTC)
            .withBean(ReorderExplanationSnapshotClient.class, () -> mock(ReorderExplanationSnapshotClient.class))
            .withBean(ReorderExplanationInputPort.class, () -> mock(ReorderExplanationInputPort.class))
            .withBean(ReorderExplanationExecutionPort.class, () -> mock(ReorderExplanationExecutionPort.class))
            .withBean(JobContextReadProcessor.class, () -> mock(JobContextReadProcessor.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class));
    }
}
