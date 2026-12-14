package com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.support;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.DENIED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.GRANTED;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess.UNAVAILABLE;

import com.commercefoundry.domainlayer.operationsassistant.adapter.out.client.feign.AssistantSalesQuestionExecutionAccessClient;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantSalesQuestionExecutionAccess;
import feign.FeignException;
import feign.Request;
import feign.Response;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class AssistantSalesQuestionExecutionAccessInternalResponseSupport {

    private static final int MAX_BODY_BYTES = 4096;
    private static final Request REDACTED_REQUEST = Request.create(
        Request.HttpMethod.GET, "/internal/v1/assistant-sales-question-execution-access/{memberId}", Map.of(), null, null, null);
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final CircuitBreakerRegistry circuits;

    public AssistantSalesQuestionExecutionAccess lookup(AssistantSalesQuestionExecutionAccessClient client, long requesterId) {
        try {
            return circuits.circuitBreaker("auth-service").executeSupplier(() -> read(client, requesterId));
        } catch (RuntimeException unavailable) {
            return UNAVAILABLE;
        }
    }

    private static AssistantSalesQuestionExecutionAccess read(AssistantSalesQuestionExecutionAccessClient client, long requesterId) {
        try (Response response = request(client, requesterId)) {
            int status = response.status();
            if (status >= 400 && status < 500) {
                // 기존 서킷의 4xx 제외 규칙을 사용하되 요청 경로·헤더·응답 원문은 보관하지 않는다.
                throw new FeignException.FeignClientException(status, "Assistant execution access request rejected", REDACTED_REQUEST, null, Map.of());
            }
            if (status >= 500) {
                throw sourceUnavailable();
            }
            if (status != 200 || response.body() == null || !isJson(response)) {
                return UNAVAILABLE;
            }
            byte[] bytes = response.body().asInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BODY_BYTES) {
                return UNAVAILABLE;
            }
            var root = JSON.readTree(bytes);
            var header = root.path("dataHeader");
            var success = header.path("success");
            var allowed = root.path("dataBody").path("allowed");
            if (!success.isBoolean() || !success.booleanValue() || !allowed.isBoolean()
                || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")) {
                return UNAVAILABLE;
            }
            return allowed.booleanValue() ? GRANTED : DENIED;
        } catch (JacksonException | InvalidMediaTypeException invalid) {
            return UNAVAILABLE;
        } catch (IOException unavailable) {
            throw sourceUnavailable();
        }
    }

    private static Response request(AssistantSalesQuestionExecutionAccessClient client, long requesterId) {
        try {
            return client.lookup(requesterId);
        } catch (RuntimeException unavailable) {
            // Feign 예외의 요청자 ID나 토큰이 서킷 이벤트에 남지 않게 한다.
            throw sourceUnavailable();
        }
    }

    private static boolean isJson(Response response) {
        var types = response.headers().get(HttpHeaders.CONTENT_TYPE);
        return types != null && types.size() == 1
            && MediaType.APPLICATION_JSON.equalsTypeAndSubtype(MediaType.parseMediaType(types.iterator().next()));
    }

    private static IllegalStateException sourceUnavailable() {
        return new IllegalStateException("Assistant execution access source unavailable");
    }
}
