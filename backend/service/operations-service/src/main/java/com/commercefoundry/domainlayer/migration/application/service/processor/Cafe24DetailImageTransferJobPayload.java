package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

/**
 * 취득 작업 입력. 원본 주소는 싣지 않고 실행할 때 product-service 에서 읽는다.
 *
 * @param requestKeySha256 같은 요청의 재전송과 같은 상품의 다른 요청을 가른다
 */
record Cafe24DetailImageTransferJobPayload(long memberId, long productId, String requestKeySha256) {

    static Cafe24DetailImageTransferJobPayload read(ObjectMapper mapper, String json) {
        Cafe24DetailImageTransferJobPayload payload;
        try {
            payload = json == null ? null : mapper.readerFor(Cafe24DetailImageTransferJobPayload.class)
                .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(json);
        } catch (JacksonException exception) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE);
        }
        if (payload == null || payload.memberId < 1 || payload.productId < 1 || payload.requestKeySha256 == null) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_UNAVAILABLE);
        }
        return payload;
    }
}
