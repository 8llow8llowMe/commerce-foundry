package com.commercefoundry.domainlayer.migration.adapter.out.client.support;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24TargetCategoryClient;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class Cafe24TargetCategoryInternalResponseSupport {

    // 원본 JSON에서 중복 키와 후행 토큰을 검사하고 숫자 ID의 문자열 강제 변환을 피한다.
    private static final ObjectReader RESPONSE_READER = JsonMapper.builder().build().readerFor(JsonNode.class)
        .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final CircuitBreaker circuitBreaker;

    public Cafe24TargetCategoryInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker("product-service");
    }

    public Set<Long> fetch(Cafe24TargetCategoryClient client, List<Long> ids) {
        ResponseEntity<byte[]> response;
        try {
            response = circuitBreaker.executeSupplier(() -> client.existingCategoryIds(ids));
        } catch (RuntimeException failure) {
            // Feign/서킷/서비스 토큰 오류의 원문과 cause를 경계 밖에 전달하지 않는다.
            throw unavailable();
        }
        if (response == null || response.getStatusCode().value() != HttpStatus.OK.value() || response.getBody() == null) {
            throw unavailable();
        }

        JsonNode body;
        try {
            body = RESPONSE_READER.readValue(response.getBody());
        } catch (JacksonException malformed) {
            throw unavailable();
        }
        if (body == null || !body.isObject()) {
            throw unavailable();
        }
        var header = body.path("dataHeader");
        var success = header.path("success");
        var data = body.path("dataBody");
        if (!success.isBoolean() || !success.booleanValue()
            || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")
            || !data.isArray() || data.size() > ids.size()) {
            throw unavailable();
        }

        Map<String, Integer> requestedPositions = new HashMap<>();
        for (int i = 0; i < ids.size(); i++) {
            requestedPositions.put(Long.toString(ids.get(i)), i);
        }
        Set<Long> found = new HashSet<>();
        int previousPosition = -1;
        for (JsonNode raw : data) {
            Integer position = raw.isString() ? requestedPositions.get(raw.stringValue()) : null;
            if (position == null || position <= previousPosition) {
                throw unavailable();
            }
            found.add(ids.get(position));
            previousPosition = position;
        }
        return found;
    }

    private static MigrationException unavailable() {
        return new MigrationException(MigrationErrorCode.TARGET_CATEGORY_LOOKUP_UNAVAILABLE);
    }
}
