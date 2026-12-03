package com.commercefoundry.domainlayer.conversation.adapter.out.client;

import com.commercefoundry.ai.client.AiException;
import com.commercefoundry.ai.client.AiUsage;
import com.commercefoundry.ai.metering.AiCallContext;
import com.commercefoundry.ai.metering.AiCallHandle;
import com.commercefoundry.ai.metering.AiCallInterceptor;
import com.commercefoundry.ai.metering.AiCallOutcome;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.ReserveRequest;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportAiUsageClient.SettleRequest;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.ByteBuffer;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** support-service가 모델을 부르기 전에 operations에서 월 한도를 예약한다. 정산 장애는 ai-core의 원래 결과를 바꾸지 않는다. */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "support.ai", name = "enabled", havingValue = "true")
public class SupportAiUsageMeteringInterceptor implements AiCallInterceptor {

    private static final String BUDGET_EXCEEDED_CODE = "AI_USAGE_001";
    private static final int MAX_ERROR_BODY_BYTES = 16 * 1024;
    private static final Pattern CALL_ID = Pattern.compile("[1-9][0-9]{0,18}");

    private final SupportAiUsageClient client;
    private final JsonMapper json;
    private final CircuitBreaker circuit;

    public SupportAiUsageMeteringInterceptor(SupportAiUsageClient client, JsonMapper json, CircuitBreakerRegistry circuits) {
        this.client = client;
        this.json = json;
        this.circuit = circuits.circuitBreaker("operations-service");
    }

    @Override
    public AiCallHandle before(AiCallContext context) {
        ReserveRequest request = new ReserveRequest(context.feature(), context.promptVersion(), context.callerRef(), context.requestedModel(),
            context.maxTokens(), context.inputChars(), context.imageCount(), context.structured(), context.provider());
        try {
            return circuit.executeSupplier(() -> new LedgerHandle(readCallId(client.reserve(request)), context.feature()));
        } catch (FeignException failure) {
            if (failure.status() == 429 && isBudgetExceeded(failure)) {
                throw new AiException(AiException.Reason.BUDGET_EXCEEDED, context.feature());
            }
            log.warn("Support AI usage reservation failed. status={}", failure.status());
            throw meteringFailed(context.feature());
        } catch (RuntimeException failure) {
            log.warn("Support AI usage reservation unavailable.");
            throw meteringFailed(context.feature());
        }
    }

    @Override
    public void after(AiCallHandle handle, AiCallOutcome outcome) {
        if (!(handle instanceof LedgerHandle reservation)) {
            return;
        }

        boolean interrupted = Thread.currentThread().isInterrupted();
        try {
            boolean applied = circuit.executeSupplier(() -> readApplied(client.settle(reservation.callId(), toSettlement(outcome))));
            if (!applied) {
                log.info("Support AI usage settlement was already closed or inapplicable.");
            }
        } catch (FeignException failure) {
            log.warn("Support AI usage settlement failed. status={}", failure.status());
            throw meteringFailed(reservation.feature());
        } catch (RuntimeException failure) {
            log.warn("Support AI usage settlement unavailable.");
            throw meteringFailed(reservation.feature());
        } finally {
            // 자리 대기 중 인터럽트로 NOT_SENT가 된 호출도 정산은 한 번 시도한다. 호출자의 인터럽트 상태는 유지한다.
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean isBudgetExceeded(FeignException failure) {
        return failure.responseBody()
            .filter(body -> body.remaining() <= MAX_ERROR_BODY_BYTES)
            .map(this::isBudgetEnvelope)
            .orElse(false);
    }

    private boolean isBudgetEnvelope(ByteBuffer body) {
        ByteBuffer copy = body.asReadOnlyBuffer();
        byte[] bytes = new byte[copy.remaining()];
        copy.get(bytes);
        try {
            JsonNode header = json.readTree(bytes).path("dataHeader");
            JsonNode success = header.path("success");
            JsonNode code = header.path("resultCode");
            return success.isBoolean() && !success.booleanValue() && code.isString() && BUDGET_EXCEEDED_CODE.equals(code.stringValue());
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    private static long readCallId(JsonNode response) {
        JsonNode id = successBody(response).path("callId");
        if (!id.isString() || !CALL_ID.matcher(id.stringValue()).matches()) {
            throw new IllegalArgumentException("Invalid usage reservation id");
        }
        return Long.parseLong(id.stringValue());
    }

    private static boolean readApplied(JsonNode response) {
        JsonNode applied = successBody(response).path("applied");
        if (!applied.isBoolean()) {
            throw new IllegalArgumentException("Invalid usage settlement response");
        }
        return applied.booleanValue();
    }

    private static JsonNode successBody(JsonNode response) {
        if (response == null) {
            throw new IllegalArgumentException("Missing usage response");
        }
        JsonNode header = response.path("dataHeader");
        JsonNode success = header.path("success");
        JsonNode code = header.path("resultCode");
        JsonNode body = response.path("dataBody");
        if (!success.isBoolean() || !success.booleanValue() || (!code.isMissingNode() && !code.isNull()) || !body.isObject()) {
            throw new IllegalArgumentException("Invalid usage response");
        }
        return body;
    }

    private static SettleRequest toSettlement(AiCallOutcome outcome) {
        AiUsage usage = outcome.usage();
        return new SettleRequest(outcome.status().name(), usage == null ? null : usage.inputTokens(), usage == null ? null : usage.outputTokens(),
            usage == null ? null : usage.cacheCreationInputTokens(), usage == null ? null : usage.cacheReadInputTokens(),
            outcome.model(), outcome.reason() == null ? null : outcome.reason().name(), outcome.statusCode(), outcome.messageId(), outcome.elapsedMs());
    }

    private static AiException meteringFailed(String feature) {
        return new AiException(AiException.Reason.METERING_FAILED, feature);
    }

    private record LedgerHandle(long callId, String feature) implements AiCallHandle {
    }
}
