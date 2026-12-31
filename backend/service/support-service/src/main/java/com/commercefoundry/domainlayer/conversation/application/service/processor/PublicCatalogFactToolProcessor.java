package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.ai.client.AiContent;
import com.commercefoundry.ai.client.AiTool;
import com.commercefoundry.ai.client.AiToolCall;
import com.commercefoundry.domainlayer.conversation.application.port.out.CatalogToolSelectionPort.ToolOption;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Language;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Query;
import com.commercefoundry.domainlayer.conversation.application.port.out.PublicCatalogEvidencePort.Resource;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.Product;
import com.commercefoundry.domainlayer.conversation.application.port.out.query.PublicCatalogEvidence.SizeChart;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 서버가 승인한 상품 한 건에만 공개 근거 도구를 등록한다. 상담 턴이나 모델 호출은 이 경계 밖이다. */
@Component
@RequiredArgsConstructor
public class PublicCatalogFactToolProcessor {

    static final String PRODUCT_SOURCE_PREFIX = "public-product:";
    static final String SIZE_CHART_SOURCE_PREFIX = "public-size-chart:";

    private static final int MAX_ARGUMENT_BYTES = 256;
    private static final int MAX_RESULT_BYTES = 8 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        // 근거 JSON 의 해시를 답변과 함께 저장한다 — 같은 사실이면 인스턴스가 달라도 같은 글이어야 한다(#222)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .build();

    private final PublicCatalogEvidencePort catalog;

    /** 모델이 고를 수 있는 도구의 이름과 설명. 상품 아이디가 든 인수 스키마는 넘기지 않는다. */
    public static List<ToolOption> options() {
        return Arrays.stream(Tool.values()).map(tool -> new ToolOption(tool.name, tool.description)).toList();
    }

    /** 상품 선택과 언어 결정은 호출하는 서버의 책임이다. 도구 인수는 이 승인 범위를 변경할 수 없다. */
    public RegisteredTools register(long approvedProductId, Language language) {
        if (approvedProductId <= 0) {
            throw new IllegalArgumentException("승인된 상품 아이디는 양수여야 합니다.");
        }
        return new RegisteredTools(catalog, approvedProductId, Objects.requireNonNull(language, "language"));
    }

    public enum EvidenceComparison {
        UNCHANGED,
        CHANGED_OR_MISSING,
        UNVERIFIABLE
    }

    public static final class RegisteredTools {

        private final PublicCatalogEvidencePort catalog;
        private final long approvedProductId;
        private final Language language;
        private final List<AiTool> definitions;

        private RegisteredTools(PublicCatalogEvidencePort catalog, long approvedProductId, Language language) {
            this.catalog = catalog;
            this.approvedProductId = approvedProductId;
            this.language = language;
            this.definitions = Arrays.stream(Tool.values()).map(tool -> tool.definition(approvedProductId)).toList();
        }

        public List<AiTool> definitions() {
            return definitions;
        }

        public AiContent.ToolResult execute(AiToolCall call) {
            return read(call).result();
        }

        /** 등록된 같은 도구로 검증할 수 있는 변경과 확인할 수 없는 실패를 구분한다. */
        public EvidenceComparison compareEvidence(AiToolCall call, AiContent.ToolResult expected) {
            if (expected.error() || !call.id().equals(expected.callId())) {
                return EvidenceComparison.UNVERIFIABLE;
            }
            var current = read(call);
            if (current.confirmedMissing()) {
                return EvidenceComparison.CHANGED_OR_MISSING;
            }
            if (current.result().error()) {
                return EvidenceComparison.UNVERIFIABLE;
            }
            return expected.equals(current.result()) ? EvidenceComparison.UNCHANGED : EvidenceComparison.CHANGED_OR_MISSING;
        }

        private Execution read(AiToolCall call) {
            var tool = Arrays.stream(Tool.values()).filter(candidate -> candidate.name.equals(call.name())).findFirst().orElse(null);
            if (tool == null) {
                return error(call, "TOOL_NOT_REGISTERED");
            }
            if (!matchesApprovedProduct(call.argumentsJson())) {
                return error(call, "INVALID_TOOL_ARGUMENTS");
            }
            PublicCatalogEvidence evidence;
            try {
                evidence = catalog.read(new Query(approvedProductId, language, tool.resource));
            } catch (RuntimeException sourceFailure) {
                return error(call, "PUBLIC_SOURCE_UNAVAILABLE");
            }
            return result(call, tool, evidence);
        }

        private boolean matchesApprovedProduct(String argumentsJson) {
            if (argumentsJson.length() > MAX_ARGUMENT_BYTES
                || argumentsJson.getBytes(StandardCharsets.UTF_8).length > MAX_ARGUMENT_BYTES) {
                return false;
            }
            try {
                var arguments = JSON.readTree(argumentsJson);
                return arguments.isObject() && arguments.size() == 1
                    && Long.toString(approvedProductId).equals(arguments.path("productId").stringValue());
            } catch (JacksonException invalid) {
                return false;
            }
        }

        private Execution result(AiToolCall call, Tool tool, PublicCatalogEvidence evidence) {
            if (evidence == null) {
                return error(call, "INVALID_PUBLIC_EVIDENCE");
            }
            if (evidence instanceof PublicCatalogEvidence.Missing missing) {
                return switch (missing) {
                    case NO_SIZE_CHART -> tool == Tool.SIZE_CHART
                        ? error(call, "NO_PUBLIC_SIZE_CHART", true) : error(call, "INVALID_PUBLIC_EVIDENCE");
                    case NOT_PUBLIC_OR_MISSING -> error(call, "PUBLIC_PRODUCT_NOT_FOUND", true);
                    case TIMEOUT -> error(call, "PUBLIC_SOURCE_TIMEOUT");
                    case UNAVAILABLE -> error(call, "PUBLIC_SOURCE_UNAVAILABLE");
                };
            }
            String sourceId = tool.sourcePrefix + approvedProductId;
            Map<String, ?> facts = switch (evidence) {
                case Product product when tool == Tool.PRODUCT && sourceId.equals(product.sourceId()) && hasProductFacts(product) ->
                    Map.of("sourceId", sourceId, "name", product.name(), "status", product.status(),
                        "optionGroups", product.optionGroups(), "skus", product.skus());
                case SizeChart chart when tool == Tool.SIZE_CHART && sourceId.equals(chart.sourceId()) && hasSizeFacts(chart) ->
                    Map.of("sourceId", sourceId, "unit", chart.unit(), "columns", chart.columns(), "rows", chart.rows());
                default -> null;
            };
            if (facts == null) {
                return error(call, "INVALID_PUBLIC_EVIDENCE");
            }
            byte[] bytes = JSON.writeValueAsBytes(facts);
            if (bytes.length > MAX_RESULT_BYTES) {
                return error(call, "PUBLIC_RESULT_TOO_LARGE");
            }
            return new Execution(AiContent.toolResult(call.id(), new String(bytes, StandardCharsets.UTF_8)), false);
        }

        private static boolean hasProductFacts(Product product) {
            return product.name() != null && !product.name().isBlank() && product.status() != null;
        }

        private static boolean hasSizeFacts(SizeChart chart) {
            return chart.unit() != null && !chart.columns().isEmpty() && !chart.rows().isEmpty()
                && chart.rows().stream().allMatch(row -> !row.cells().isEmpty());
        }

        private static Execution error(AiToolCall call, String errorCode) {
            return error(call, errorCode, false);
        }

        private static Execution error(AiToolCall call, String errorCode, boolean confirmedMissing) {
            return new Execution(AiContent.toolError(call.id(), "{\"code\":\"" + errorCode + "\"}"), confirmedMissing);
        }

        private record Execution(AiContent.ToolResult result, boolean confirmedMissing) {
        }
    }

    private enum Tool {
        PRODUCT("read_public_product", "Read public name, options and sale status for the approved product.", Resource.PRODUCT,
            PRODUCT_SOURCE_PREFIX),
        SIZE_CHART("read_public_size_chart", "Read public size measurements for the approved product.", Resource.SIZE_CHART, SIZE_CHART_SOURCE_PREFIX);

        private final String name;
        private final String description;
        private final Resource resource;
        private final String sourcePrefix;

        Tool(String name, String description, Resource resource, String sourcePrefix) {
            this.name = name;
            this.description = description;
            this.resource = resource;
            this.sourcePrefix = sourcePrefix;
        }

        private AiTool definition(long approvedProductId) {
            return new AiTool(name, description, """
                {"type":"object","properties":{"productId":{"type":"string","enum":["%s"]}},
                 "required":["productId"],"additionalProperties":false}
                """.formatted(Long.toString(approvedProductId)));
        }
    }
}
