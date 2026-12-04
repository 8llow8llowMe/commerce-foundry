package com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client;

import com.commercefoundry.domainlayer.reorderexplanation.adapter.out.client.feign.ReorderExplanationSnapshotClient;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Uncertainty;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationErrorCode;
import com.commercefoundry.domainlayer.reorderexplanation.application.exception.ReorderExplanationException;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationRegistrationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationSnapshotPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import feign.Response;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 등록 때 Product의 제한된 설명 입력을 읽고, 실행 때는 SKU와 세대 일치만 확인한다. */
@RequiredArgsConstructor
public class ReorderExplanationSnapshotClientAdapter implements ReorderExplanationSnapshotPort, ReorderExplanationRegistrationSnapshotPort {

    private static final int MAX_BODY_BYTES = 16 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();
    private static final Snapshot UNAVAILABLE = new Snapshot(503, null);

    private final ReorderExplanationSnapshotClient client;

    @Override
    public State check(Key key) {
        return switch (lookup(key).status()) {
            case 200 -> State.CURRENT;
            case 404, 409 -> State.STALE;
            default -> State.UNAVAILABLE;
        };
    }

    @Override
    public Facts load(Key key) {
        var snapshot = lookup(key);
        return switch (snapshot.status()) {
            case 200 -> readFacts(snapshot.data());
            case 404 -> throw new ReorderExplanationException(ReorderExplanationErrorCode.SNAPSHOT_NOT_FOUND);
            case 409 -> throw new ReorderExplanationException(ReorderExplanationErrorCode.SNAPSHOT_STALE);
            default -> throw new ReorderExplanationException(ReorderExplanationErrorCode.UNAVAILABLE);
        };
    }

    private Snapshot lookup(Key key) {
        try (Response response = client.get(key.skuId(), key.calculatedAt().toString())) {
            int status = response.status();
            if (status != 200 && status != 404 && status != 409) {
                return UNAVAILABLE;
            }

            Response.Body body = response.body();
            if (body == null) {
                return UNAVAILABLE;
            }
            byte[] bytes = body.asInputStream().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BODY_BYTES) {
                return UNAVAILABLE;
            }

            JsonNode root = JSON.readTree(bytes);
            JsonNode header = root.path("dataHeader");
            JsonNode success = header.path("success");
            JsonNode resultCode = header.path("resultCode");
            JsonNode data = root.path("dataBody");
            if (!success.isBoolean()) {
                return UNAVAILABLE;
            }
            if (status == 200) {
                return success.booleanValue() && (resultCode.isMissingNode() || resultCode.isNull()) && matches(data, key)
                    ? new Snapshot(status, data) : UNAVAILABLE;
            }
            String expectedCode = status == 404 ? "STOCK_REORDER_004" : "STOCK_REORDER_005";
            return !success.booleanValue() && (data.isMissingNode() || data.isNull()) && expectedCode.equals(resultCode.stringValue())
                ? new Snapshot(status, null) : UNAVAILABLE;
        } catch (IOException | RuntimeException unavailable) {
            // 내부 토큰, 응답 원문, 예외 메시지를 호출자에게 넘기지 않는다.
            return UNAVAILABLE;
        }
    }

    private static Facts readFacts(JsonNode data) {
        try {
            var name = data.path("productName");
            var leadTime = data.path("leadTimeDays");
            var incoming = data.path("incomingQuantity");
            var uncertaintyCodes = data.path("uncertainties");
            if (!name.isString() || !uncertaintyCodes.isArray()) {
                throw new IllegalArgumentException();
            }
            var uncertainties = new ArrayList<Uncertainty>();
            for (JsonNode code : uncertaintyCodes) {
                if (!code.isString()) {
                    throw new IllegalArgumentException();
                }
                uncertainties.add(Uncertainty.valueOf(code.stringValue()));
            }
            return new Facts(name.stringValue(), Math.toIntExact(integer(data.path("salesWindowDays"))),
                Math.toIntExact(integer(data.path("effectiveDays"))), integer(data.path("netSoldQuantity")), integer(data.path("recentSoldQuantity")),
                integer(data.path("previousSoldQuantity")), integer(data.path("availableQuantity")),
                leadTime.isNull() ? null : Math.toIntExact(integer(leadTime)), incoming.isNull() ? null : integer(incoming), uncertainties);
        } catch (RuntimeException invalid) {
            throw new ReorderExplanationException(ReorderExplanationErrorCode.UNAVAILABLE);
        }
    }

    private static long integer(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException();
        }
        return node.longValue();
    }

    private static boolean matches(JsonNode data, Key key) {
        JsonNode calculatedAt = data.path("calculatedAt");
        return Long.toString(key.skuId()).equals(data.path("skuId").stringValue())
            && calculatedAt.isString()
            && key.calculatedAt().equals(Instant.parse(calculatedAt.stringValue()));
    }

    private record Snapshot(int status, JsonNode data) {
    }
}
