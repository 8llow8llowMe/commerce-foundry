package com.commercefoundry.domainlayer.operationsassistant.adapter.out.ai;

import com.commercefoundry.ai.client.AiClient;
import com.commercefoundry.ai.client.AiClient.SingleDispatchOptions;
import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiRequest;
import com.commercefoundry.domainlayer.operationsassistant.application.port.out.AssistantModelPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.ObjectMapper;

final class AssistantResponsesAdapter implements AssistantModelPort {

    static final String CLASSIFICATION = "assistant-classification";
    static final String ROUTINE = "assistant-routine";
    static final String IMPORTANT = "assistant-important";
    static final String FINANCIAL = "assistant-financial";

    private static final int PROMPT_VERSION = 1;
    private static final Duration ACQUIRE_TIMEOUT = Duration.ofSeconds(3);
    private static final SingleDispatchOptions CLASSIFY_LIMITS = new SingleDispatchOptions(Duration.ofSeconds(20), ACQUIRE_TIMEOUT, 512);
    private static final SingleDispatchOptions SELECT_LIMITS = new SingleDispatchOptions(Duration.ofSeconds(90), ACQUIRE_TIMEOUT, 2048);
    private static final String CLASSIFY = """
        서버 작업 종류를 분류하세요. SIMPLE_SUMMARY는 ROUTINE, OPERATIONS_ANALYSIS와 SUPPORT_DRAFT는 IMPORTANT,
        NET_SALES는 FINANCIAL입니다. tier 필드만 반환하세요.
        """;
    private static final String SELECT = """
        운영자가 서버 작업을 이해하는 데 유용한 근거를 제공된 목록에서 고르세요.
        목록에 있는 근거 ID만 중요도 순서대로 1~3개 고르고 같은 ID는 반복하지 마세요.
        숫자를 계산하거나 새 금액을 제시하지 마세요. 실제 처리나 권한 변경을 요청하지 마세요.
        """;

    private final AiClient client;
    private final ObjectMapper mapper;

    AssistantResponsesAdapter(AiClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    @Override
    public Tier classify(Task task, long jobId) {
        var request = request(CLASSIFICATION, CLASSIFY, task.name(), jobId);
        try {
            return client.completeSingleDispatch(request, Classification.class,
                result -> task.matches(result.tier()) ? List.of() : List.of("invalid tier"), CLASSIFY_LIMITS).value().tier();
        } catch (AiException failure) {
            throw translate(failure, Failure.Reason.INVALID_CLASSIFICATION);
        }
    }

    @Override
    public List<String> selectFacts(Task task, Tier tier, List<Fact> facts, long jobId) {
        String feature = switch (tier) {
            case ROUTINE -> ROUTINE;
            case IMPORTANT -> IMPORTANT;
            case FINANCIAL -> FINANCIAL;
        };
        var request = request(feature, SELECT, mapper.writeValueAsString(new SelectionInput(task, facts)), jobId);
        Set<String> available = facts.stream().map(Fact::id).collect(Collectors.toUnmodifiableSet());
        try {
            return client.completeSingleDispatch(request, Selection.class,
                result -> validIds(result.factIds(), available) ? List.of() : List.of("invalid fact IDs"), SELECT_LIMITS).value().factIds();
        } catch (AiException failure) {
            throw translate(failure, Failure.Reason.INVALID_SELECTION);
        }
    }

    private static boolean validIds(List<String> ids, Set<String> available) {
        return ids != null && !ids.isEmpty() && ids.size() <= 3
            && ids.stream().allMatch(id -> id != null && available.contains(id))
            && new HashSet<>(ids).size() == ids.size();
    }

    private static AiRequest request(String feature, String system, String prompt, long jobId) {
        return new AiRequest(feature, system, prompt, List.of(), PROMPT_VERSION).withCallerRef("job:" + jobId);
    }

    private static Failure translate(AiException failure, Failure.Reason invalid) {
        var reason = switch (failure.reason()) {
            case INVALID_RESPONSE -> invalid;
            case BUDGET_EXCEEDED -> Failure.Reason.BUDGET_EXCEEDED;
            case BUSY, RATE_LIMITED, UNAVAILABLE, METERING_FAILED -> Failure.Reason.UNAVAILABLE;
            default -> Failure.Reason.REJECTED;
        };
        return new Failure(reason, failure.reason().retryable());
    }

    record Classification(@JsonProperty(required = true) Tier tier) {
    }

    record Selection(@JsonProperty(required = true) List<String> factIds) {
    }

    private record SelectionInput(Task task, List<Fact> facts) {
    }
}
