package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.prompt.PromptTemplates;
import com.commercefoundry.ai.prompt.PromptValues;
import com.commercefoundry.domainlayer.conversation.application.port.out.FaqDecisionPort;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
public class FaqDecisionAiAdapter implements FaqDecisionPort {

    public static final String FEATURE = "support-faq";
    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(5), Duration.ofMillis(500), 64);

    private final AiClient client;
    private final PromptTemplates templates;
    private final JsonMapper json;

    @Override
    public boolean permitsAnswer(long conversationId, long sourceCustomerMessageId, String publishedTitle) {
        // 제목은 게시 지식의 구조화된 데이터다. 원본 질문, 지식 본문, 자격 증명은 모델 요청에 싣지 않는다.
        String candidate = json.writeValueAsString(new Candidate(publishedTitle));
        var request = templates.get(FEATURE).render(PromptValues.create().put("candidate", candidate))
            .withCallerRef("conversation:" + conversationId + ":" + sourceCustomerMessageId);
        return Boolean.TRUE.equals(client.completeSingleDispatch(request, Decision.class, FaqDecisionAiAdapter::validate, LIMITS).value().publish());
    }

    private static List<String> validate(Decision decision) {
        return decision.publish() == null ? List.of("게시 선택 값이 필요합니다.") : List.of();
    }

    public record Decision(Boolean publish) {
    }

    private record Candidate(String title) {
    }
}
