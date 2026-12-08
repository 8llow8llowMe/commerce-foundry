package com.commercefoundry.domainlayer.contributionmargin.adapter.out.client.support;

import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure;
import com.commercefoundry.domainlayer.contributionmargin.application.model.ContributionMarginSourceFailure.Kind;
import com.commercefoundry.shared.commerce.CurrencyCode;
import feign.FeignException;
import feign.codec.DecodeException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ContributionMarginSourceInternalResponseSupport {

    private final CircuitBreakerRegistry registry;
    private final ObjectReader responseReader;

    public ContributionMarginSourceInternalResponseSupport(CircuitBreakerRegistry registry, JsonMapper mapper) {
        this.registry = registry;
        this.responseReader = mapper.readerFor(JsonNode.class)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    /** 조회 장애와 원천 응답 계약 위반을 구분하며 원격 본문·원인은 버린다. */
    public <T> T body(String service, Supplier<Response<T>> call) {
        return body(service, Map.of(), call);
    }

    private <T> T body(String service, Map<Integer, String> boundsCodes, Supplier<Response<T>> call) {
        Response<T> response;
        try {
            response = registry.circuitBreaker(service).executeSupplier(call);
        } catch (FeignException.FeignClientException exception) {
            // 공유 서킷이 원래 4xx를 무시한 뒤 정형 한도·범위 응답만 분리한다.
            String bounds = boundsCodes.get(exception.status());
            throw new ContributionMarginSourceFailure(bounds != null && hasFailureCode(exception, bounds) ? Kind.OUT_OF_BOUNDS : Kind.REJECTED);
        } catch (DecodeException exception) {
            throw rejected();
        } catch (FeignException | CallNotPermittedException exception) {
            throw new ContributionMarginSourceFailure(Kind.UNAVAILABLE);
        }
        if (response == null || response.dataHeader() == null || !response.dataHeader().success() || response.dataBody() == null) {
            throw new ContributionMarginSourceFailure(Kind.REJECTED);
        }
        return response.dataBody();
    }

    /** 원문으로 중복 필드와 후행 토큰을 거절하고, 소유 원천의 정형 모순은 가용성 장애와 구분한다. */
    public JsonNode jsonBody(String service, String inconsistentCode, Supplier<ResponseEntity<String>> call) {
        return jsonBody(service, inconsistentCode, Map.of(), call);
    }

    public JsonNode jsonBody(String service, String inconsistentCode, Map<Integer, String> boundsCodes, Supplier<ResponseEntity<String>> call) {
        var response = body(service, boundsCodes, () -> {
            try {
                return Response.success(call.get());
            } catch (FeignException.InternalServerError exception) {
                if (hasFailureCode(exception, inconsistentCode)) {
                    return Response.fail(inconsistentCode, null);
                }
                throw exception;
            }
        });

        try {
            if (response.getStatusCode().value() != 200 || response.getBody() == null) {
                throw rejected();
            }
            return successfulBody(response.getBody());
        } catch (JacksonException exception) {
            throw rejected();
        }
    }

    private boolean hasFailureCode(FeignException exception, String expectedCode) {
        try {
            JsonNode envelope = responseReader.readValue(exception.contentUTF8());
            if (envelope == null) {
                return false;
            }
            var header = envelope.path("dataHeader");
            var success = header.path("success");
            var code = header.path("resultCode");
            return success.isBoolean() && !success.booleanValue() && code.isString() && expectedCode.equals(code.stringValue())
                && envelope.path("dataBody").isNull();
        } catch (JacksonException invalidBody) {
            return false;
        }
    }

    private JsonNode successfulBody(String response) {
        JsonNode envelope = responseReader.readValue(response);
        if (envelope == null) {
            throw rejected();
        }
        var header = envelope.path("dataHeader");
        var success = header.path("success");
        var body = envelope.path("dataBody");
        if (!success.isBoolean() || !success.booleanValue() || !body.isObject()
            || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")) {
            throw rejected();
        }
        return body;
    }

    public static CurrencyCode currency(JsonNode node) {
        return CurrencyCode.valueOf(string(node));
    }

    public static Instant instant(JsonNode node) {
        return Instant.parse(string(node));
    }

    public static long id(JsonNode node) {
        String text = string(node);
        long id = Long.parseLong(text);
        if (id <= 0 || !Long.toString(id).equals(text)) {
            throw rejected();
        }
        return id;
    }

    public static String string(JsonNode node) {
        if (!node.isString()) {
            throw rejected();
        }
        return node.stringValue();
    }

    public static JsonNode required(JsonNode object, String name) {
        var node = object.path(name);
        if (node.isMissingNode()) {
            throw rejected();
        }
        return node;
    }

    public static <T> List<T> array(JsonNode node, Function<JsonNode, T> map) {
        if (!node.isArray()) {
            throw rejected();
        }
        List<T> items = new ArrayList<>();
        node.forEach(item -> items.add(map.apply(item)));
        return items;
    }

    public static ContributionMarginSourceFailure outOfBounds() {
        return new ContributionMarginSourceFailure(Kind.OUT_OF_BOUNDS);
    }

    public static ContributionMarginSourceFailure rejected() {
        return new ContributionMarginSourceFailure(Kind.REJECTED);
    }
}
