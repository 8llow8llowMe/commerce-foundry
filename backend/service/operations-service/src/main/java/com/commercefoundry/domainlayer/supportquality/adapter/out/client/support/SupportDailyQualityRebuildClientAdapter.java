package com.commercefoundry.domainlayer.supportquality.adapter.out.client.support;

import static com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildRemoteFailure.Code.SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE;
import static com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildRemoteFailure.Code.SUPPORT_QUALITY_REBUILD_REJECTED;
import static com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildRemoteFailure.Code.SUPPORT_QUALITY_REBUILD_UNAVAILABLE;

import com.commercefoundry.domainlayer.supportquality.adapter.out.client.feign.SupportDailyQualityRebuildClient;
import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildPayload;
import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildRemoteFailure;
import com.commercefoundry.domainlayer.supportquality.application.port.out.SupportDailyQualityRebuildPort;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
public class SupportDailyQualityRebuildClientAdapter implements SupportDailyQualityRebuildPort {

    private static final Request REDACTED_REQUEST = Request.create(
        Request.HttpMethod.POST, "/internal/v1/support/metrics/daily-rebuilds", Map.of(), null, null, null);

    private final SupportDailyQualityRebuildClient client;
    private final CircuitBreaker circuitBreaker;

    public SupportDailyQualityRebuildClientAdapter(SupportDailyQualityRebuildClient client, CircuitBreakerRegistry registry) {
        this.client = client;
        this.circuitBreaker = registry.circuitBreaker("support-daily-quality-rebuild");
    }

    @Override
    public void rebuild(SupportDailyQualityRebuildPayload payload) {
        var request = new SupportDailyQualityRebuildClient.Request(payload.metricDate().toString(), payload.asOf().toString());
        try {
            requireSuccess(circuitBreaker.executeSupplier(() -> call(request)));
        } catch (CallNotPermittedException ignored) {
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_UNAVAILABLE);
        } catch (FeignException.FeignClientException ignored) {
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_REJECTED);
        }
    }

    private ResponseEntity<JsonNode> call(SupportDailyQualityRebuildClient.Request request) {
        try {
            return client.rebuild(request);
        } catch (UncheckedIOException ignored) {
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_UNAVAILABLE);
        } catch (FeignException exception) {
            int status = exception.status();
            if (status >= 400 && status < 500) {
                // 기존 서킷의 4xx 제외 규칙을 적용하면서 요청·응답은 이벤트에 남기지 않는다.
                throw new FeignException.FeignClientException(
                    status, "Support daily quality rebuild rejected", REDACTED_REQUEST, null, Map.of());
            }
            // 응답 본문을 읽는 중의 소켓 오류도 Spring 디코더 예외에 감싸질 수 있다.
            if ((status >= 500 && status < 600) || (status < 0 && exception instanceof RetryableException)
                || NestedExceptionUtils.getMostSpecificCause(exception) instanceof IOException) {
                throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_UNAVAILABLE);
            }
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE);
        } catch (RuntimeException ignored) {
            // 서명·인코딩 예외에도 원 요청이나 헤더가 있을 수 있으므로 원인을 서킷에 싣지 않는다.
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_REJECTED);
        }
    }

    private static void requireSuccess(ResponseEntity<JsonNode> response) {
        JsonNode root = response == null ? null : response.getBody();
        if (response == null || response.getStatusCode().value() != HttpStatus.OK.value() || root == null || !root.isObject()) {
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE);
        }
        JsonNode header = root.path("dataHeader");
        JsonNode success = header.path("success");
        if (!success.isBoolean() || !success.booleanValue() || !root.path("dataBody").isNull()
            || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")) {
            throw new SupportDailyQualityRebuildRemoteFailure(SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE);
        }
    }
}
