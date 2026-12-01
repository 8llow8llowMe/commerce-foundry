package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import feign.Response;
import java.io.IOException;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Product 응답에서 SKU와 세대만 확인한다. 실행 핸들러를 연결할 때 명시적으로 조립한다. */
@RequiredArgsConstructor
public class ReorderExplanationSnapshotClientAdapter implements ReorderExplanationSnapshotPort {

    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final ReorderExplanationSnapshotClient client;

    @Override
    public State check(Key key) {
        try (Response response = client.get(key.skuId(), key.calculatedAt().toString())) {
            int status = response.status();
            if (status != 200 && status != 404 && status != 409) {
                return State.UNAVAILABLE;
            }

            Response.Body body = response.body();
            if (body == null) {
                return State.UNAVAILABLE;
            }
            byte[] bytes = body.asInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BODY_BYTES) {
                return State.UNAVAILABLE;
            }

            JsonNode root = JSON.readTree(bytes);
            JsonNode header = root.path("dataHeader");
            JsonNode success = header.path("success");
            JsonNode resultCode = header.path("resultCode");
            JsonNode data = root.path("dataBody");
            if (!success.isBoolean()) {
                return State.UNAVAILABLE;
            }
            if (status == 200) {
                return success.booleanValue() && (resultCode.isMissingNode() || resultCode.isNull()) && matches(data, key)
                    ? State.CURRENT : State.UNAVAILABLE;
            }
            String expectedCode = status == 404 ? "STOCK_REORDER_004" : "STOCK_REORDER_005";
            return !success.booleanValue() && (data.isMissingNode() || data.isNull()) && expectedCode.equals(resultCode.stringValue())
                ? State.STALE : State.UNAVAILABLE;
        } catch (IOException | RuntimeException unavailable) {
            // 내부 토큰, 응답 원문, 예외 메시지를 호출자에게 넘기지 않는다.
            return State.UNAVAILABLE;
        }
    }

    private static boolean matches(JsonNode data, Key key) {
        JsonNode calculatedAt = data.path("calculatedAt");
        return Long.toString(key.skuId()).equals(data.path("skuId").stringValue())
            && calculatedAt.isString()
            && key.calculatedAt().equals(Instant.parse(calculatedAt.stringValue()));
    }
}
