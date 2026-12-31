package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.ai.prompt.PromptValues;
import com.commercefoundry.domainlayer.conversation.application.port.out.CatalogToolSelectionPort;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"support.ai.enabled", "support.catalog-answer.enabled"}, havingValue = "true")
public class CatalogToolSelectionAiAdapter implements CatalogToolSelectionPort {

    public static final String FEATURE = "support-catalog";
    static final String NONE = "NONE";
    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(5), Duration.ofMillis(500), 64);

    private final AiClient client;
    private final PromptTemplates templates;
    private final JsonMapper json;

    @Override
    public Optional<String> select(long conversationId, long sourceCustomerMessageId, String maskedQuestion, List<ToolOption> tools) {
        // 저장된 마스킹 본문과 도구의 이름 · 설명만 보낸다. 상품 · 회원 식별자와 도구 인수 스키마는 싣지 않는다.
        var request = templates.get(FEATURE)
            .render(PromptValues.create().put("tools", json.writeValueAsString(tools)).put("question", json.writeValueAsString(new Question(maskedQuestion))))
            .withCallerRef("conversation:" + conversationId + ":" + sourceCustomerMessageId);
        String tool = client.completeSingleDispatch(request, Selection.class, selection -> validate(selection, tools), LIMITS).value().tool();
        return registered(tool, tools) ? Optional.of(tool) : Optional.empty();
    }

    /** 등록된 이름 또는 {@code NONE} 만 받는다. 대소문자나 공백이 다르면 다른 값이다. */
    private static List<String> validate(Selection selection, List<ToolOption> tools) {
        return NONE.equals(selection.tool()) || registered(selection.tool(), tools) ? List.of() : List.of("등록된 도구 이름 또는 NONE 이 필요합니다.");
    }

    private static boolean registered(String tool, List<ToolOption> tools) {
        return tools.stream().anyMatch(option -> option.name().equals(tool));
    }

    public record Selection(String tool) {
    }

    private record Question(String question) {
    }
}
