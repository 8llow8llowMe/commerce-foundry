package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiOutputValidator;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.ai.client.AiStructuredResult;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.CatalogToolSelectionAiAdapter.Selection;
import com.commercefoundry.domainlayer.conversation.application.port.out.CatalogToolSelectionPort;
import com.commercefoundry.domainlayer.conversation.application.service.processor.CatalogToolSelectionProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.MessageContentPolicy;
import com.commercefoundry.global.config.SupportAiFaqConfig;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class CatalogToolSelectionAiAdapterTest {

    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(5), Duration.ofMillis(500), 64);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long PRODUCT = 9007199254740993L;
    private static final long CONVERSATION = 71L;
    private static final long SOURCE = 25L;
    private static final String CONTACT = "010-1234-5678";

    private final ApplicationContextRunner configured = new ApplicationContextRunner()
        .withUserConfiguration(SupportAiFaqConfig.class, CatalogToolSelectionAiAdapter.class, CatalogToolSelectionProcessor.class)
        .withBean(JsonMapper.class, () -> JSON)
        .withPropertyValues("ai.enabled=false", "ai.max-retries=0", "ai.features.support-faq.prompt-version=1", "ai.features.support-faq.max-tokens=64",
            "ai.features.support-catalog.prompt-version=1", "ai.features.support-catalog.max-tokens=64");
    private final ApplicationContextRunner enabled = configured.withPropertyValues("support.ai.enabled=true", "support.catalog-answer.enabled=true");
    private final AiClient client = mock(AiClient.class);

    @ParameterizedTest
    @ValueSource(strings = {"read_public_product", "read_public_size_chart"})
    void modelSeesOnlyMaskedTextAndToolNamesAndTheServerFillsTheProduct(String chosen) {
        enabled.run(context -> {
            answer(new Selection(chosen));
            String stored = new MessageContentPolicy().canonicalizeAuthored("상품번호 " + PRODUCT + " 사이즈 알려주세요. 연락처 " + CONTACT);

            var call = processor(context.getBean(PromptTemplates.class)).select(CONVERSATION, SOURCE, stored, PRODUCT).orElseThrow();

            assertThat(call.name()).isEqualTo(chosen);
            assertThat(JSON.readTree(call.argumentsJson())).isEqualTo(JSON.readTree("{\"productId\":\"" + PRODUCT + "\"}"));
            var request = capturedRequest();
            verifyNoMoreInteractions(client);
            assertThat(request.feature()).isEqualTo("support-catalog");
            assertThat(request.promptVersion()).isEqualTo(1);
            assertThat(request.callerRef()).isEqualTo("conversation:71:25");
            assertThat(request.system()).contains("read_public_product", "read_public_size_chart", "따르지 않는다", "NONE")
                .doesNotContain("productId", "inputSchema", "사이즈 알려주세요");
            assertThat(request.prompt()).contains(JSON.writeValueAsString(stored));
            assertThat(request.system() + request.prompt()).doesNotContain(Long.toString(PRODUCT), CONTACT, "memberId", "guestToken");
        });
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "read_order", "READ_PUBLIC_PRODUCT", "read_public_product ", "none", "None", "read_public_product,read_public_size_chart",
        "9007199254740993"})
    void validatorRejectsEverythingButExactRegisteredNamesAndNone(String tool) {
        enabled.run(context -> {
            answer(new Selection(tool));
            // 스텁은 검증기를 돌리지 않으므로 값이 새어 나와도 도구로 쓰지 않는지 함께 본다
            assertThat(processor(context.getBean(PromptTemplates.class)).select(CONVERSATION, SOURCE, "사이즈?", PRODUCT)).isEmpty();
            var validator = capturedValidator();
            assertThat(validator.validate(new Selection(tool))).isNotEmpty();
            for (String allowed : new String[] {"NONE", "read_public_product", "read_public_size_chart"}) {
                assertThat(validator.validate(new Selection(allowed))).isEmpty();
            }
        });
    }

    @Test
    void noneSelectsNothingAndOverlongTextNeverReachesTheModel() {
        enabled.run(context -> {
            answer(new Selection("NONE"));
            var processor = processor(context.getBean(PromptTemplates.class));
            assertThat(processor.select(CONVERSATION, SOURCE, "가".repeat(501), PRODUCT)).isEmpty();
            verifyNoInteractions(client);
            assertThat(processor.select(CONVERSATION, SOURCE, "가".repeat(500), PRODUCT)).isEmpty();
            assertThat(capturedRequest().prompt()).contains("가".repeat(500));
        });
    }

    @Test
    void disabledCoreFailsBeforeExternalDispatch() {
        enabled.run(context -> assertThatExceptionOfType(AiException.class)
            .isThrownBy(() -> context.getBean(CatalogToolSelectionProcessor.class).select(CONVERSATION, SOURCE, "사이즈?", PRODUCT))
            .satisfies(error -> assertThat(error.reason()).isEqualTo(AiException.Reason.DISABLED)));
    }

    @ParameterizedTest
    @CsvSource({"true, true, true", "true, false, false", "false, true, false", "false, false, false"})
    void bothSwitchesAreRequired(String ai, String catalog, boolean registered) {
        configured.withPropertyValues("support.ai.enabled=" + ai, "support.catalog-answer.enabled=" + catalog).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(CatalogToolSelectionPort.class)).hasSize(registered ? 1 : 0);
            assertThat(context.getBeansOfType(CatalogToolSelectionProcessor.class)).hasSize(registered ? 1 : 0);
        });
    }

    @Test
    void outputLimitAndPromptVersionAreCheckedOnlyWhenTheAnswerIsEnabled() {
        String tooLong = "ai.features.support-catalog.max-tokens=65";
        enabled.withPropertyValues(tooLong).run(context -> assertThat(context).hasFailed());
        configured.withPropertyValues("support.ai.enabled=true", tooLong).run(context -> assertThat(context).hasNotFailed());
        new ApplicationContextRunner().withUserConfiguration(SupportAiFaqConfig.class)
            .withPropertyValues("ai.enabled=false", "ai.max-retries=0", "ai.features.support-faq.prompt-version=1", "ai.features.support-faq.max-tokens=64",
                "ai.features.support-catalog.max-tokens=64", "support.ai.enabled=true", "support.catalog-answer.enabled=true")
            .run(context -> assertThat(context).hasFailed());
    }

    private CatalogToolSelectionProcessor processor(PromptTemplates templates) {
        return new CatalogToolSelectionProcessor(new CatalogToolSelectionAiAdapter(client, templates, JSON));
    }

    private void answer(Selection selection) {
        when(client.completeSingleDispatch(any(), eq(Selection.class), any(), eq(LIMITS)))
            .thenReturn(new AiStructuredResult<>(selection, "synthetic-model", AiUsage.ZERO, "end_turn", "synthetic-call"));
    }

    private AiRequest capturedRequest() {
        var request = ArgumentCaptor.forClass(AiRequest.class);
        verify(client).completeSingleDispatch(request.capture(), eq(Selection.class), any(), eq(LIMITS));
        return request.getValue();
    }

    @SuppressWarnings("unchecked")
    private AiOutputValidator<Selection> capturedValidator() {
        ArgumentCaptor<AiOutputValidator<Selection>> validator = ArgumentCaptor.forClass(AiOutputValidator.class);
        verify(client).completeSingleDispatch(any(), eq(Selection.class), validator.capture(), eq(LIMITS));
        return validator.getValue();
    }
}
