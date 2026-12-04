package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.ai;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.json.JsonMapper;

/** 재주문 설명의 단일 전송 어댑터. 작업을 활성화하는 단계에서 명시적으로 조립한다. */
public final class ReorderExplanationAiAdapter implements ReorderExplanationProviderPort {

    public static final String FEATURE = "reorder-explanation";
    private static final int PROMPT_VERSION = 1;
    private static final int MAX_EXPLANATION_LENGTH = 300;
    // 미전송 대기를 한 번 더 하더라도 요청과 작업 실행 한도(75초) 사이에 여유를 둔다.
    private static final SingleDispatchOptions LIMITS = new SingleDispatchOptions(Duration.ofSeconds(20), Duration.ofSeconds(5), 160);
    private static final String SYSTEM = """
        주어진 판매·재고 집계만 사용해 재주문 추천을 이해하는 데 도움이 되는 설명을 한국어 평문 한 줄로 작성하세요.
        정보가 부족하거나 미확인인 값은 추정하지 말고 그 한계를 설명하세요.
        추천 수량과 금액을 계산하거나 제시하지 마세요. 마크업, 링크, 개인정보는 쓰지 마세요.
        설명은 300자 이하이며 explanation 필드 하나만 반환하세요.
        """;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiClient aiClient;

    public ReorderExplanationAiAdapter(AiClient aiClient) {
        this.aiClient = Objects.requireNonNull(aiClient, "aiClient");
    }

    @Override
    public String generate(Facts facts) {
        Objects.requireNonNull(facts, "facts");
        try {
            AiRequest request = new AiRequest(FEATURE, SYSTEM, JSON.writeValueAsString(facts), List.of(), PROMPT_VERSION);
            Explanation output = aiClient.completeSingleDispatch(request, Explanation.class, ReorderExplanationAiAdapter::validate, LIMITS).value();
            // 작업 프로세서는 저장 전 평문·마크업·PII를 다시 검증하고 시즌 비교 한계를 붙인다.
            return JSON.writeValueAsString(output);
        } catch (AiException failure) {
            throw switch (failure.reason()) {
                case BUSY, METERING_FAILED -> new NotSent();
                case BUDGET_EXCEEDED -> new BudgetExceeded();
                default -> generationFailed();
            };
        } catch (RuntimeException failed) {
            throw generationFailed();
        }
    }

    private static List<String> validate(Explanation result) {
        String explanation = result.explanation();
        if (explanation == null || explanation.isBlank() || explanation.strip().length() > MAX_EXPLANATION_LENGTH) {
            return List.of("설명 길이가 허용 범위를 벗어났습니다.");
        }
        return List.of();
    }

    private static IllegalStateException generationFailed() {
        return new IllegalStateException("재주문 설명의 단일 전송 결과를 확인하지 못했습니다.");
    }

    record Explanation(@JsonProperty(required = true) String explanation) {
        @Override
        public String toString() {
            return "Explanation[redacted]";
        }
    }
}
