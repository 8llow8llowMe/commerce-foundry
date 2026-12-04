package com.commercefoundry.domainlayer.reorderexplanation.application.service.processor;

import com.commercefoundry.ai.masking.PiiMasker;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.reorderexplanation.application.command.PrepareReorderExplanationInputCommand.Facts;
import com.commercefoundry.domainlayer.reorderexplanation.application.port.out.ReorderExplanationProviderPort;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationExecution.Result;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput;
import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** 저장 데이터와 provider 응답의 경계. 파싱 실패의 원문은 작업 오류에 남기지 않는다. */
record ReorderExplanationJobPayload(Key key, String inputHash) {

    private static final JsonMapper JSON = JsonMapper.builder().enable(
        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
        DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
        DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
        DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
        DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY
    ).disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT).disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern NON_PLAIN = Pattern.compile(
        "(?i)[<>\\[\\]\\x60*_\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]|^\\s*(?:#{1,6}|[-+]|\\d+[.)])\\s|~~|https?\\s*:|\\bwww\\.|"
            + "\\b[a-z0-9][a-z0-9.-]*\\.[a-z]{2,}\\b|&(?:#\\d+|#x[0-9a-f]+|[a-z]+);"
    );
    private static final PiiMasker MASKER = new PiiMasker(Map.of());
    static final String SEASON_LIMIT = "시즌 비교 자료가 충분하지 않습니다.";

    static ReorderExplanationJobPayload parse(String json) {
        try {
            if (json == null || json.length() > 512) {
                throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
            }
            JsonNode root = JSON.readTree(json);
            if (root == null || !root.isObject() || root.size() != 4 || !root.path("skuId").isIntegralNumber() || !root.path("skuId").canConvertToLong()
                || !root.path("calculatedAt").isString() || !root.path("recipeVersion").isString() || !root.path("inputHash").isString()) {
                throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
            }

            String recipe = root.path("recipeVersion").stringValue();
            String hash = root.path("inputHash").stringValue();
            if (!"v1".equals(recipe) || !HASH.matcher(hash).matches()) {
                throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
            }
            return new ReorderExplanationJobPayload(new Key(root.path("skuId").longValue(), Instant.parse(root.path("calculatedAt").stringValue()), recipe), hash);
        } catch (RuntimeException invalid) {
            throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
        }
    }

    ReorderExplanationProviderPort.Facts project(ReorderExplanationInput prepared) {
        try {
            String raw = prepared.factsJson();
            if (!key.equals(prepared.key()) || !inputHash.equals(prepared.inputHash()) || raw.length() > 4_096
                || !inputHash.equals(ReorderExplanationInputProcessor.sha256(raw))) {
                throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
            }

            Facts stored = JSON.readValue(raw, Facts.class);
            if (stored == null || stored.productName() == null) {
                throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
            }
            return new ReorderExplanationProviderPort.Facts(stored.salesWindowDays(), stored.effectiveDays(), stored.netSoldQuantity(), stored.recentSoldQuantity(),
                stored.previousSoldQuantity(), stored.availableQuantity(), stored.leadTimeDays(), stored.incomingQuantity(), stored.uncertainties());
        } catch (RuntimeException invalid) {
            throw ReorderExplanationJobFailure.INPUT_INVALID.failure();
        }
    }

    static Result parseExplanation(String json, Instant generatedAt) {
        try {
            if (json == null || json.length() > 2_048) {
                throw ReorderExplanationJobFailure.RESULT_INVALID.failure();
            }
            JsonNode root = JSON.readTree(json);
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("explanation").isString()) {
                throw ReorderExplanationJobFailure.RESULT_INVALID.failure();
            }
            String raw = Normalizer.normalize(root.path("explanation").stringValue(), Normalizer.Form.NFKC);
            String text = raw.strip();
            if (text.isEmpty() || text.length() > 300 || NON_PLAIN.matcher(raw).find() || !MASKER.mask(text, List.of()).equals(text)) {
                throw ReorderExplanationJobFailure.RESULT_INVALID.failure();
            }
            return new Result(text.endsWith(SEASON_LIMIT) ? text : text + " " + SEASON_LIMIT, generatedAt);
        } catch (RuntimeException invalid) {
            throw ReorderExplanationJobFailure.RESULT_INVALID.failure();
        }
    }

    static JobOutcome outcome(Result result) {
        return new JobOutcome(JSON.writeValueAsString(new OutcomeFields(result.explanation(), result.generatedAt().toString())));
    }

    static JobRequest request(ReorderExplanationInput input) {
        Key key = input.key();
        String payload = JSON.writeValueAsString(new InputFields(key.skuId(), key.calculatedAt().toString(), key.recipeVersion(), input.inputHash()));
        String dedupKey = "reorder-explanation:" + key.skuId() + ":" + key.calculatedAt() + ":" + key.recipeVersion();
        return new JobRequest(JobRequesterAccess.REORDER_EXPLANATION, payload, dedupKey, input.requestedByMemberId(), 0, null);
    }

    private record InputFields(long skuId, String calculatedAt, String recipeVersion, String inputHash) {
    }

    record OutcomeFields(String explanation, String generatedAt) {
    }
}
