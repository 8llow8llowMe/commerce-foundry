package com.commercefoundry.domainlayer.pagedocument.domain.model;

import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.DOCUMENT_SIZE;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.DOCUMENT_STRUCTURE;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.SCHEMA_VERSION;
import static com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason.TITLE;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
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
    private static final int SCHEMA_V1 = 1;
    private static final int SCHEMA_V2 = 2;
    private static final String[] LAYOUT_FIELDS = {"type", "desktopSpan", "mobileSpan"};
    /** 의미 있는 이미지의 대체 텍스트 언어. 국문 · 영문 둘 다 필수이고 다른 언어 키는 받지 않는다 (2026-12-16 결정) */
    private static final String[] ALT_LOCALES = {"ko", "en"};
    private static final int MAX_ALT_LENGTH = 160;
    private static final int MAX_TITLE_LENGTH = 100;
    private static final int MAX_BODY_LENGTH = 2048;
    /** 빈칸으로 그려지지만 공백 분류가 아닌 문자(한글 채움 · 반각 한글 채움 · 점자 빈칸) — 대체 텍스트를 이것만으로 채울 수 없다. */
    private static final Set<Integer> INVISIBLE_FILLERS = Set.of(0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800);
    private static final Set<String> MARKS = Set.of("bold", "italic");
    private static final Set<String> SPACER_SIZES = Set.of("sm", "md", "lg");
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,18}");
    // MediaUploadKey 와 같은 lowercase canonical UUID. UUID.fromString 은 대문자 · 짧은 자리도 받아 원문과 다른 문자열이 같은 자산이 된다
    private static final Pattern ASSET_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16).maxNumberLength(32)
                .maxStringLength(MAX_BYTES).build()).build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .build();

    private final String title;
    private final int schemaVersion;
    private final String documentJson;
    private final Set<Long> productIds;
    private final Set<Long> lookIds;
    private final Set<UUID> assetIds;

    private PageDraft(String title, int schemaVersion, String documentJson, BlockValidator validator) {
        this.title = title;
        this.schemaVersion = schemaVersion;
        this.documentJson = documentJson;
        this.productIds = Set.copyOf(validator.productIds);
        this.lookIds = Set.copyOf(validator.lookIds);
        this.assetIds = Set.copyOf(validator.assetIds);
    }

    /**
     * @param schemaV2Writable 스키마 2(이미지 블록) 문서를 받는다. 닫혀 있으면 블록 구조를 보기 전에 스키마 2 문서를 미지원 스키마로 거절한다
     */
    public static PageDraft parse(String title, String documentJson, boolean schemaV2Writable) {
        if (title == null || title.isBlank() || !safeText(title, MAX_TITLE_LENGTH)) {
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
        int schemaVersion = schemaVersion(root.get("schemaVersion"), schemaV2Writable);
        var validator = new BlockValidator(schemaVersion);
        validator.blocks(root.get("blocks"), 1);
        return new PageDraft(title, schemaVersion, documentJson, validator);
    }

    public String title() {
        return title;
    }

    public int schemaVersion() {
        return schemaVersion;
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

    /** 문서가 참조한 페이지 이미지 자산. 스키마 1 문서와 이미지가 없는 스키마 2 문서는 비어 있다. */
    public Set<UUID> assetIds() {
        return assetIds;
    }

    private static int schemaVersion(JsonNode value, boolean schemaV2Writable) {
        if (value.isIntegralNumber() && value.canConvertToInt()) {
            int version = value.intValue();
            if (version == SCHEMA_V1 || (version == SCHEMA_V2 && schemaV2Writable)) {
                return version;
            }
        }
        throw new PageDocumentException(SCHEMA_VERSION);
    }

    private static boolean safeText(String text, int maxLength) {
        return safeText(text, maxLength, false);
    }

    private static boolean safeText(String text, int maxLength, boolean allowLineFeed) {
        return !text.isEmpty() && text.length() <= maxLength && text.codePoints().noneMatch(cp ->
            cp == '<' || cp == '>' || (Character.isISOControl(cp) && !(allowLineFeed && cp == '\n'))
                || Character.getType(cp) == Character.FORMAT || Character.getType(cp) == Character.SURROGATE);
    }

    /**
     * 원문을 고치지 않고 저장하므로 다듬을 공백이 없는 값만 받는다 — 앞뒤 공백을 다듬은 결과가 원문과 같아야 한다.
     * 공백만 있는 값도 다듬으면 비어 이 조건에서 거절된다. 값 안쪽의 C0 · C1 제어문자(줄 바꿈 · 탭 등)는 {@link #safeText} 가 거절하지만,
     * 안쪽의 U+2028 · U+2029 는 제목 · 텍스트와 같이 받는다(맨 앞 · 뒤면 여기서 거절).
     */
    private static boolean alreadyTrimmed(String text) {
        return !text.isEmpty() && !space(text.codePointAt(0)) && !space(text.codePointBefore(text.length()));
    }

    /**
     * 공백 · 결합 기호와 한글 채움 문자 · 점자 빈칸을 제외한 글자가 하나라도 있는지 확인한다.
     */
    private static boolean visible(String text) {
        return text.codePoints().anyMatch(cp -> !space(cp) && !INVISIBLE_FILLERS.contains(cp)
            && Character.getType(cp) != Character.NON_SPACING_MARK
            && Character.getType(cp) != Character.ENCLOSING_MARK
            && Character.getType(cp) != Character.COMBINING_SPACING_MARK);
    }

    /** {@link String#strip()} 의 공백에 더해 줄 바꿈 없는 공백(U+00A0 · U+2007 · U+202F)도 다듬을 공백으로 본다. */
    private static boolean space(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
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
        private final int schemaVersion;
        private final Set<Long> productIds = new HashSet<>();
        private final Set<Long> lookIds = new HashSet<>();
        private final Set<UUID> assetIds = new HashSet<>();
        private int count;

        private BlockValidator(int schemaVersion) {
            this.schemaVersion = schemaVersion;
        }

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
                    case "hero" -> hero(block);
                    case "story", "detail" -> storyOrDetail(block);
                    case "spacer" -> {
                        JsonNode size = content(block, "size");
                        require(size.isString() && SPACER_SIZES.contains(size.stringValue()));
                    }
                    case "product" -> productIds.add(reference(content(block, "productId")));
                    case "look" -> lookIds.add(reference(content(block, "lookId")));
                    case "image" -> image(block, true);
                    default -> throw new PageDocumentException(DOCUMENT_STRUCTURE);
                }
            }
        }

        private void hero(JsonNode block) {
            if (block.has("image")) {
                layout(block, "title", "image");
                image(block.get("image"), false);
            } else {
                layout(block, "title");
            }
            localizedText(block.get("title"), MAX_TITLE_LENGTH, false);
        }

        private void storyOrDetail(JsonNode block) {
            if (block.has("image")) {
                layout(block, "title", "body", "image");
                image(block.get("image"), false);
            } else {
                layout(block, "title", "body");
            }
            localizedText(block.get("title"), MAX_TITLE_LENGTH, false);
            localizedText(block.get("body"), MAX_BODY_LENGTH, true);
        }

        private static void localizedText(JsonNode text, int maxLength, boolean allowLineFeed) {
            if (text.has("en")) {
                fields(text, "ko", "en");
                visibleText(text.get("en"), maxLength, allowLineFeed);
            } else {
                fields(text, "ko");
            }
            visibleText(text.get("ko"), maxLength, allowLineFeed);
        }

        private static void visibleText(JsonNode value, int maxLength, boolean allowLineFeed) {
            require(value.isString());
            String text = value.stringValue();
            require(safeText(text, maxLength, allowLineFeed) && visible(text));
        }

        private void image(JsonNode image, boolean withLayout) {
            require(schemaVersion == SCHEMA_V2);
            // 장식 이미지는 대체 텍스트 키 자체가 없고, 의미 있는 이미지는 국문 · 영문 대체 텍스트를 반드시 가진다. 누락 · null · 문자열 등 다른 값은 거절한다
            JsonNode decorative = image.get("decorative");
            require(decorative != null && decorative.isBoolean());
            boolean isDecorative = decorative.booleanValue();
            String[] imageFields = isDecorative ? new String[] {"assetId", "decorative"} : new String[] {"assetId", "decorative", "alt"};
            if (withLayout) {
                layout(image, imageFields);
            } else {
                fields(image, imageFields);
            }
            if (!isDecorative) {
                alt(image.get("alt"));
            }
            JsonNode assetId = image.get("assetId");
            require(assetId.isString() && ASSET_ID.matcher(assetId.stringValue()).matches());
            assetIds.add(UUID.fromString(assetId.stringValue()));
        }

        /** {@code alt} 는 {@code ko} · {@code en} 두 키만 가진 객체다. 각 값은 제목 · 텍스트와 같은 안전 문자 규칙으로 1~160 UTF-16 단위다. */
        private static void alt(JsonNode alt) {
            fields(alt, ALT_LOCALES);
            for (String locale : ALT_LOCALES) {
                JsonNode text = alt.get(locale);
                require(text.isString() && alreadyTrimmed(text.stringValue()) && safeText(text.stringValue(), MAX_ALT_LENGTH)
                    && visible(text.stringValue()));
            }
        }

        private static JsonNode content(JsonNode block, String field) {
            layout(block, field);
            return block.get(field);
        }

        /** 배치 필드(type · desktopSpan · mobileSpan)와 블록 종류별 필드만 정확히 있는지 확인한다. */
        private static void layout(JsonNode block, String... contentFields) {
            String[] required = Arrays.copyOf(LAYOUT_FIELDS, LAYOUT_FIELDS.length + contentFields.length);
            System.arraycopy(contentFields, 0, required, LAYOUT_FIELDS.length, contentFields.length);
            fields(block, required);
            span(block.get("desktopSpan"));
            span(block.get("mobileSpan"));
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
