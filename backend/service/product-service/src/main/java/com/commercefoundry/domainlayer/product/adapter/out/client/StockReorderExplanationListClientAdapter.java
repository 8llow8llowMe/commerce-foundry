package com.commercefoundry.domainlayer.product.adapter.out.client;

import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationListClient;
import com.commercefoundry.domainlayer.product.adapter.out.client.feign.StockReorderExplanationListClient.Lookup;
import com.commercefoundry.domainlayer.product.adapter.out.client.support.StockReorderExplanationListResponseSupport;
import com.commercefoundry.domainlayer.product.application.port.out.StockReorderExplanationListPort;
import com.commercefoundry.domainlayer.product.application.port.out.query.StockReorderExplanationQueryResult;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class StockReorderExplanationListClientAdapter implements StockReorderExplanationListPort {

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private final StockReorderExplanationListClient client;
    private final StockReorderExplanationListResponseSupport responses;

    @Override
    public Map<Long, StockReorderExplanationQueryResult> findVisible(Instant calculatedAt, List<Long> skuIds, long requestedByMemberId) {
        try {
            byte[] body = responses.read(() -> client.findVisible(new Lookup(calculatedAt.toString(), skuIds, requestedByMemberId)));
            return body.length == 0 ? Map.of() : readResults(JSON.readTree(body), calculatedAt, Set.copyOf(skuIds));
        } catch (RuntimeException unavailable) {
            // 보조 읽기 실패 때 기존 추천 목록을 그대로 내보내며 내부 응답 원문을 노출하지 않는다.
            return Map.of();
        }
    }

    private static Map<Long, StockReorderExplanationQueryResult> readResults(JsonNode envelope, Instant calculatedAt, Set<Long> requestedSkus) {
        var header = envelope.path("dataHeader");
        var body = envelope.path("dataBody");
        var items = body.path("items");
        if (!header.path("success").isBoolean() || !header.path("success").booleanValue() || header.hasNonNull("resultCode")
            || !calculatedAt.equals(timestamp(body.path("calculatedAt"))) || !items.isArray() || items.size() > requestedSkus.size()) {
            return Map.of();
        }
        var results = new HashMap<Long, StockReorderExplanationQueryResult>();
        for (JsonNode item : items) {
            var sku = item.path("skuId");
            var explanation = item.path("explanation");
            if (!sku.isString() || !sku.stringValue().matches("[1-9][0-9]{0,18}") || !explanation.isString()
                || explanation.stringValue().isBlank() || explanation.stringValue().length() > 400) {
                return Map.of();
            }
            long skuId = Long.parseLong(sku.stringValue());
            Instant generatedAt = timestamp(item.path("generatedAt"));
            if (!requestedSkus.contains(skuId) || results.containsKey(skuId) || generatedAt == null || generatedAt.isBefore(calculatedAt)) {
                return Map.of();
            }
            results.put(skuId, new StockReorderExplanationQueryResult(explanation.stringValue(), generatedAt));
        }
        return Map.copyOf(results);
    }

    private static Instant timestamp(JsonNode value) {
        if (!value.isString()) {
            return null;
        }
        Instant time = Instant.parse(value.stringValue());
        return time.getNano() % 1_000 == 0 ? time : null;
    }
}
