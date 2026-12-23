package com.commercefoundry.domainlayer.migration.adapter.out.client.support;

import feign.FeignException;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/** product-service 의 상세 이미지 internal API 두 개가 같이 쓰는 응답 봉투 읽기. 어긋난 이유나 본문은 돌려주지 않는다. */
final class Cafe24DetailImageInternalResponses {

    static final String PRODUCT_DISABLED_CODE = "PRODUCT_DETAIL_IMAGE_001";
    static final String PRODUCT_NOT_FOUND_CODE = "PRODUCT_001";
    private static final int MAX_ERROR_BODY_BYTES = 4096;

    private static final ObjectReader RESPONSE_READER = JsonMapper.builder().build().readerFor(JsonNode.class)
        .with(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private Cafe24DetailImageInternalResponses() {
    }

    /** 오류 응답의 결과 코드. 읽을 수 없으면 null 이다. */
    static String resultCode(FeignException rejection) {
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

    /** 성공 봉투의 {@code dataBody}. 봉투가 계약과 다르면 비어 있다. */
    static Optional<JsonNode> dataBody(byte[] body) {
        if (body == null) {
            return Optional.empty();
        }
        JsonNode root;
        try {
            root = RESPONSE_READER.readValue(body);
        } catch (JacksonException malformed) {
            return Optional.empty();
        }
        if (root == null || !root.isObject()) {
            return Optional.empty();
        }
        var header = root.path("dataHeader");
        var success = header.path("success");
        if (!success.isBoolean() || !success.booleanValue()
            || header.hasNonNull("resultCode") || header.hasNonNull("resultMessage") || header.hasNonNull("fieldErrors")) {
            return Optional.empty();
        }
        return Optional.of(root.path("dataBody"));
    }

    static boolean isProduct(JsonNode data, long productId) {
        var id = data.path("productId");
        return id.isString() && Long.toString(productId).equals(id.stringValue());
    }

    static boolean isCount(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
    }
}
