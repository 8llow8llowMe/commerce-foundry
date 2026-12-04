package com.commercefoundry.domainlayer.product.adapter.out.client;

import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationJobClient;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationJobClient.Registration;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.StockReorderException;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderExplanationJobPort;
import feign.FeignException;
import java.nio.ByteBuffer;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class StockReorderExplanationJobClientAdapter implements StockReorderExplanationJobPort {

    private static final int MAX_ERROR_BODY_BYTES = 4_096;
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final StockReorderExplanationJobClient client;

    @Override
    public long register(long skuId, Instant calculatedAt, long requestedByMemberId) {
        var request = new Registration(skuId, calculatedAt, requestedByMemberId);
        try {
            var result = client.register(request);
            var body = result == null ? null : result.getBody();
            if (body == null || result.getStatusCode() != HttpStatus.ACCEPTED || body.dataHeader() == null
                || !body.dataHeader().success() || body.dataBody() == null || body.dataBody().jobId() == null
                || !body.dataBody().jobId().matches("[1-9][0-9]{0,18}")) {
                throw error(StockReorderErrorCode.EXPLANATION_UNAVAILABLE);
            }
            return Long.parseLong(body.dataBody().jobId());
        } catch (FeignException failure) {
            throw error(mapFailure(failure));
        } catch (StockReorderException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw error(StockReorderErrorCode.EXPLANATION_UNAVAILABLE);
        }
    }

    private static StockReorderErrorCode mapFailure(FeignException failure) {
        int status = failure.status();
        int bytes = failure.responseBody().map(ByteBuffer::remaining).orElse(0);
        if ((status != 404 && status != 409) || bytes == 0 || bytes > MAX_ERROR_BODY_BYTES) {
            return StockReorderErrorCode.EXPLANATION_UNAVAILABLE;
        }
        try {
            var body = JSON.readTree(failure.contentUTF8());
            var header = body.path("dataHeader");
            if (!header.path("success").isBoolean() || header.path("success").booleanValue()
                || !(body.path("dataBody").isNull() || body.path("dataBody").isMissingNode())) {
                return StockReorderErrorCode.EXPLANATION_UNAVAILABLE;
            }
            String code = header.path("resultCode").stringValue();
            if (status == 404 && "REORDER_EXPLANATION_001".equals(code)) {
                return StockReorderErrorCode.EXPLANATION_INPUT_NOT_FOUND;
            }
            if (status == 409 && ("REORDER_EXPLANATION_021".equals(code) || "REORDER_EXPLANATION_022".equals(code))) {
                return StockReorderErrorCode.EXPLANATION_CONFLICT;
            }
        } catch (RuntimeException malformed) {
            // 내부 응답이나 예외 원문은 고객 오류에 담지 않는다.
        }
        return StockReorderErrorCode.EXPLANATION_UNAVAILABLE;
    }

    private static StockReorderException error(StockReorderErrorCode code) {
        return new StockReorderException(code);
    }
}
