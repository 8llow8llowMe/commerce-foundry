package com.commercefoundry.domainlayer.migration.adapter.out.client.support;

import com.commercefoundry.domainlayer.migration.adapter.out.client.feign.Cafe24DetailImageSourceClient;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Source;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Sources;
import com.commercefoundry.global.support.RemoteResultCodes;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * 상세 이미지 원본 조회의 서킷 · 예외 변환과 응답 대조.
 *
 * <ul>
 *   <li>다시 불러도 같은 결과(재시도 없음) — 409 {@code PRODUCT_DETAIL_IMAGE_001}(product 쪽 꺼짐), 404 {@code PRODUCT_001}(상품 없음),
 *       그 밖의 4xx, 2xx 인데 계약과 다른 본문.</li>
 *   <li>일시적(재시도) — 408 · 429 · 5xx, 타임아웃 · 전송 실패, 서킷 열림.</li>
 * </ul>
 * 4xx 해석은 서킷 밖에서 한다. 원격 본문 · 주소 · 원인은 예외와 로그에 싣지 않는다.
 */
@Slf4j
@Component
public class Cafe24DetailImageSourceInternalResponseSupport {

    static final String PRODUCT_DISABLED_CODE = "PRODUCT_DETAIL_IMAGE_001";
    static final String PRODUCT_NOT_FOUND_CODE = "PRODUCT_001";
    /** product-service 가 한 번에 주는 원본 수와 주소 길이의 상한. */
    private static final int MAX_SOURCES = 100;
    private static final int MAX_SOURCE_LENGTH = 2048;
    private static final int MAX_ERROR_BODY_BYTES = 4096;

    private static final ObjectReader RESPONSE_READER = JsonMapper.builder().build().readerFor(JsonNode.class)
        .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final CircuitBreaker circuitBreaker;

    public Cafe24DetailImageSourceInternalResponseSupport(CircuitBreakerRegistry registry) {
        this.circuitBreaker = registry.circuitBreaker("product-service");
    }

    public Sources fetch(Cafe24DetailImageSourceClient client, long productId) {
        ResponseEntity<byte[]> response;
        try {
            response = circuitBreaker.executeSupplier(() -> client.detailImageSources(productId));
        } catch (FeignException.FeignClientException rejection) {
            throw new MigrationException(classify(rejection));
        } catch (RuntimeException failure) {
            // Feign · 서킷 · 서비스 토큰 오류의 원문과 cause 를 경계 밖에 전달하지 않는다. 원인 구분은 예외 이름으로만 남긴다.
            log.warn("cafe24 detail image source lookup failed. causeType={}", failure.getClass().getSimpleName());
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE);
        }
        if (response == null || response.getStatusCode().value() != HttpStatus.OK.value()) {
            throw untrusted();
        }
        return sourcesOf(read(response.getBody()), productId);
    }

    private static MigrationErrorCode classify(FeignException.FeignClientException rejection) {
        String resultCode = resultCode(rejection);
        if (rejection.status() == HttpStatus.CONFLICT.value() && PRODUCT_DISABLED_CODE.equals(resultCode)) {
            return MigrationErrorCode.DETAIL_IMAGE_PRODUCT_DISABLED;
        }
        if (rejection.status() == HttpStatus.NOT_FOUND.value() && PRODUCT_NOT_FOUND_CODE.equals(resultCode)) {
            return MigrationErrorCode.DETAIL_IMAGE_PRODUCT_NOT_FOUND;
        }
        log.warn("cafe24 detail image source lookup rejected. status={}, resultCode={}", rejection.status(), RemoteResultCodes.loggable(resultCode));
        return rejection.status() == HttpStatus.REQUEST_TIMEOUT.value() || rejection.status() == HttpStatus.TOO_MANY_REQUESTS.value()
            ? MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE : MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED;
    }

    private static String resultCode(FeignException rejection) {
        byte[] body = rejection.content();
        if (body == null || body.length == 0 || body.length > MAX_ERROR_BODY_BYTES) {
            return null;
        }
        try {
            JsonNode code = RESPONSE_READER.<JsonNode>readValue(body).path("dataHeader").path("resultCode");
            return code.isString() ? code.stringValue() : null;
        } catch (JacksonException malformed) {
            return null;
        }
    }

    private static JsonNode read(byte[] body) {
        if (body == null) {
            throw untrusted();
        }
        JsonNode root;
        try {
            root = RESPONSE_READER.readValue(body);
        } catch (JacksonException malformed) {
            throw untrusted();
        }
        if (root == null || !root.isObject()) {
            throw untrusted();
        }
        var header = root.path("dataHeader");
        var success = header.path("success");
        if (!success.isBoolean() || !success.booleanValue()
            || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")) {
            throw untrusted();
        }
        return root.path("dataBody");
    }

    private static Sources sourcesOf(JsonNode data, long productId) {
        var id = data.path("productId");
        var version = data.path("version");
        var unresolved = data.path("unresolvedReferences");
        var truncated = data.path("truncated");
        var items = data.path("sources");
        if (!id.isString() || !Long.toString(productId).equals(id.stringValue()) || !isCount(version) || !isCount(unresolved)
            || !truncated.isBoolean() || !items.isArray() || items.size() > MAX_SOURCES) {
            throw untrusted();
        }
        List<Source> sources = new ArrayList<>();
        Set<String> hashes = new HashSet<>();
        for (JsonNode item : items) {
            var hash = item.path("sourceSha256");
            var url = item.path("source");
            // 해시는 product-service 가 정한다. 여기서는 같은 원본을 가리키는지만 대조한다.
            if (!hash.isString() || !url.isString() || url.stringValue().isBlank() || url.stringValue().length() > MAX_SOURCE_LENGTH
                || !sha256(url.stringValue()).equals(hash.stringValue()) || !hashes.add(hash.stringValue())) {
                throw untrusted();
            }
            sources.add(new Source(hash.stringValue(), url.stringValue()));
        }
        return new Sources(productId, version.longValue(), sources, truncated.booleanValue());
    }

    private static boolean isCount(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", failure);
        }
    }

    private static MigrationException untrusted() {
        log.warn("cafe24 detail image source response does not match the contract.");
        return new MigrationException(MigrationErrorCode.DETAIL_IMAGE_SOURCES_REJECTED);
    }
}
