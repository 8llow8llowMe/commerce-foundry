package com.commercefoundry.domainlayer.pagedocument.domain.model;

import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.DOCUMENT_SIZE;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.DOCUMENT_STRUCTURE;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.SCHEMA_VERSION;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.TITLE;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 스키마 검증에 성공한 초안. 참조 존재 여부는 저장 유스케이스에서 확인한다. */
public final class PageDraft {
    private static final int MAX_BYTES = 65536;
    private static final int MAX_DEPTH = 4;
    private static final int MAX_BLOCKS = 60;
    private static final int VERSION = 1;
    private static final Set<String> MARKS = Set.of("bold", "italic");
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxNumberLength(32)
                .maxStringLength(MAX_BYTES).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .build();

    private final String title;
    private final String documentJson;
    private final Set<Long> productIds;
    private final Set<Long> lookIds;

    private PageDraft(String title, String documentJson, Set<Long> productIds, Set<Long> lookIds) {
        this.title = title;
        this.documentJson = documentJson;
        this.productIds = Set.copyOf(productIds);
        this.lookIds = Set.copyOf(lookIds);
    }

    public static PageDraft parse(String title, String documentJson) {
        if (title == null || title.isBlank() || !safeText(title, 100)) {
            throw new PageDocumentException(TITLE);
        }
        if (documentJson == null) {
            throw new PageDocumentException(DOCUMENT_STRUCTURE);
        }
        if (documentJson.length() > MAX_BYTES || documentJson.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new PageDocumentException(DOCUMENT_SIZE);
        }
        JsonNode root;
        try {
            root = JSON.readTree(documentJson);
        } catch (JacksonException exception) {
            throw new PageDocumentException(DOCUMENT_STRUCTURE);
        }
        fields(root, "schemaVersion", "blocks");
        JsonNode version = root.get("schemaVersion");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != VERSION) {
            throw new PageDocumentException(SCHEMA_VERSION);
        }
        var validator = new BlockValidator();
        validator.blocks(root.get("blocks"), 1);
        return new PageDraft(title, documentJson, validator.productIds, validator.lookIds);
    }

    public String title() {
        return title;
    }

    public int schemaVersion() {
        return VERSION;
    }

    public String documentJson() {
        return documentJson;
    }

    public Set<Long> productIds() {
        return productIds;
    }

    public Set<Long> lookIds() {
        return lookIds;
    }

    private static boolean safeText(String text, int maxLength) {
        return !text.isEmpty() && text.length() <= maxLength && text.codePoints().noneMatch(cp ->
            cp == '<' || cp == '>' || Character.isISOControl(cp)
                || Character.getType(cp) == Character.FORMAT || Character.getType(cp) == Character.SURROGATE);
    }

    private static void fields(JsonNode object, String... required) {
        require(object != null && object.isObject() && object.size() == required.length);
        for (String field : required) {
            require(object.hasNonNull(field));
        }
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new PageDocumentException(DOCUMENT_STRUCTURE);
        }
    }

    private static final class BlockValidator {
        private final Set<Long> productIds = new HashSet<>();
        private final Set<Long> lookIds = new HashSet<>();
        private int count;

        private void blocks(JsonNode blocks, int depth) {
            require(blocks.isArray() && depth <= MAX_DEPTH);
            for (JsonNode block : blocks) {
                require(++count <= MAX_BLOCKS && block.isObject() && block.path("type").isString());
                switch (block.get("type").stringValue()) {
                    case "group" -> {
                        JsonNode children = content(block, "children");
                        require(!children.isEmpty());
                        blocks(children, depth + 1);
                    }
                    case "text" -> textRuns(content(block, "runs"));
                    case "product" -> productIds.add(reference(content(block, "productId")));
                    case "look" -> lookIds.add(reference(content(block, "lookId")));
                    default -> throw new PageDocumentException(DOCUMENT_STRUCTURE);
                }
            }
        }

        private static JsonNode content(JsonNode block, String field) {
            fields(block, "type", "desktopSpan", "mobileSpan", field);
            span(block.get("desktopSpan"));
            span(block.get("mobileSpan"));
            return block.get(field);
        }

        private static void span(JsonNode value) {
            require(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 1 && value.intValue() <= 12);
        }

        private static long reference(JsonNode value) {
            require(value.isString() && POSITIVE_ID.matcher(value.stringValue()).matches());
            try {
                return Long.parseLong(value.stringValue());
            } catch (NumberFormatException exception) {
                throw new PageDocumentException(DOCUMENT_STRUCTURE);
            }
        }

        private static void textRuns(JsonNode runs) {
            require(runs.isArray() && !runs.isEmpty() && runs.size() <= 32);
            for (JsonNode run : runs) {
                fields(run, "text", "marks");
                JsonNode text = run.get("text");
                require(text.isString() && safeText(text.stringValue(), 2048));
                JsonNode marks = run.get("marks");
                require(marks.isArray() && marks.size() <= MARKS.size());
                Set<String> seen = new HashSet<>();
                for (JsonNode mark : marks) {
                    require(mark.isString() && MARKS.contains(mark.stringValue()) && seen.add(mark.stringValue()));
                }
            }
        }
    }
}
