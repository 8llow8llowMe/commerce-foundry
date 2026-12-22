package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PageDocumentDomainTest {
    private static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final String TEXT = block("text", "\"runs\":[{\"text\":\"예시 & sample\",\"marks\":[\"bold\",\"italic\"]}]");
    private static final String HERO_TITLE = "\"title\":{\"ko\":\"겨울 이야기\"}";
    private static final String ASSET = "0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64";
    private static final String OTHER_ASSET = "9a1f2e3d-4c5b-4a69-8877-665544332211";

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"A", "-new", "new-", "one--two", "한글", "store/page", "a%2Fb", " new", "new\n"})
    void slugRequiresCanonicalPathSegment(String value) {
        failsWith(() -> new PageSlug(value), Reason.SLUG);
    }

    @Test
    void appendKeepsSlugAndRequiresCurrentVersion() {
        assertThat(new PageSlug("a".repeat(80)).value()).hasSize(80);
        failsWith(() -> new PageSlug("a".repeat(81)), Reason.SLUG);
        var first = Page.create(10, new PageSlug("winter-42"));
        assertThat(first.latestVersion()).isOne();
        assertThat(first.append(1)).isEqualTo(new Page(10, first.slug(), 2));
        assertThat(first.latestVersion()).isOne();
        failsWith(() -> first.append(0), Reason.VERSION_CONFLICT);
        failsWith(() -> new Page(10, first.slug(), Integer.MAX_VALUE).append(Integer.MAX_VALUE), Reason.VERSION_CONFLICT);
    }

    @Test
    void parsesBilingualTextAndDeduplicatesReferencesAcrossNestedBlocks() {
        var product = block("product", "\"productId\":\"9223372036854775807\"");
        var look = block("look", "\"lookId\":\"22\"");
        String json = document(product + "," + block("group", "\"children\":[" + product + "," + look + "," + TEXT + "]"));
        var draft = PageDraft.parse("예시 Winter", json, false);
        assertThat(draft.schemaVersion()).isOne();
        assertThat(draft.documentJson()).isEqualTo(json);
        assertThat(draft.productIds()).containsExactly(Long.MAX_VALUE);
        assertThat(draft.lookIds()).containsExactly(22L);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        "null",
        "[]",
        "{\"schemaVersion\":1,\"schemaVersion\":1,\"blocks\":[]}",
        "{\"schemaVersion\":1,\"blocks\":[]} {}",
        "{\"schemaVersion\":1,\"blocks\":[],\"html\":\"payload\"}",
        "{\"schemaVersion\":1,\"blocks\":\"not-an-array\"}",
        "{\"schemaVersion\":1,\"blocks\":[null]}"
    })
    void rejectsInvalidRootAndAmbiguousJson(String json) {
        failsWith(() -> PageDraft.parse("Example", json, false), Reason.DOCUMENT_STRUCTURE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"3", "0", "-1", "1.0", "2.0", "\"1\"", "\"2\"", "4294967297", "4294967298"})
    void rejectsUnsupportedSchemaVersion(String version) {
        String json = "{\"schemaVersion\":" + version + ",\"blocks\":[]}";
        failsWith(() -> PageDraft.parse("Example", json, false), Reason.SCHEMA_VERSION);
        failsWith(() -> PageDraft.parse("Example", json, true), Reason.SCHEMA_VERSION);
    }

    @Test
    void closedSchemaTwoIsRejectedAsUnsupportedBeforeItsBlocksAreRead() {
        String empty = documentV2("");
        String invalid = documentV2(block("image", "\"assetId\":\"" + ASSET + "\",\"decorative\":false"));
        String legacyHtml = documentV2(block("html", "\"html\":\"<script>\""));
        for (String json : new String[] {empty, invalid, legacyHtml, documentV2(image(ASSET))}) {
            failsWith(() -> PageDraft.parse("Example", json, false), Reason.SCHEMA_VERSION);
        }
        failsWith(() -> PageDraft.parse("Example", invalid, true), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", legacyHtml, true), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void schemaOneRejectsImageBlocksEvenWhenSchemaTwoIsWritable() {
        failsWith(() -> PageDraft.parse("Example", document(image(ASSET)), false), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", document(image(ASSET)), true), Reason.DOCUMENT_STRUCTURE);
        var draft = PageDraft.parse("Example", document(TEXT), true);
        assertThat(draft.schemaVersion()).isOne();
        assertThat(draft.assetIds()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"sm", "md", "lg"})
    void acceptsSpacerAtTopLevelAndInGroupsInBothSchemas(String size) {
        String spacer = block("spacer", "\"size\":\"" + size + "\"");
        String blocks = spacer + "," + group(spacer);
        String v1 = document(blocks);
        String v2 = documentV2(blocks);

        var first = PageDraft.parse("Example", v1, false);
        assertThat(first.schemaVersion()).isOne();
        assertThat(first.documentJson()).isEqualTo(v1);
        var second = PageDraft.parse("Example", v2, true);
        assertThat(second.schemaVersion()).isEqualTo(2);
        assertThat(second.documentJson()).isEqualTo(v2);
        assertThat(second.productIds()).isEmpty();
        assertThat(second.lookIds()).isEmpty();
        assertThat(second.assetIds()).isEmpty();
        failsWith(() -> PageDraft.parse("Example", v2, false), Reason.SCHEMA_VERSION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"xl\"", "\"SM\"", "\" sm\"", "\"lg \"", "\"\"", "null", "8", "true", "{}", "[\"md\"]"})
    void rejectsInvalidSpacerSizesInBothSchemas(String size) {
        String spacer = block("spacer", "\"size\":" + size);
        failsWith(() -> PageDraft.parse("Example", document(spacer), false), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", documentV2(group(spacer)), true), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void spacerRequiresExactFieldsAndSharesTheBlockAndDepthLimits() {
        String spacer = block("spacer", "\"size\":\"md\"");
        for (String invalid : new String[] {
            "{\"type\":\"spacer\",\"desktopSpan\":1,\"mobileSpan\":12}",
            block("spacer", "\"size\":\"md\",\"style\":{\"height\":\"8rem\"}"),
            block("spacer", "\"size\":\"md\",\"children\":[" + TEXT + "]"),
            spacer.replace("\"desktopSpan\":1", "\"desktopSpan\":0"),
            spacer.replace("\"mobileSpan\":12", "\"mobileSpan\":13"),
            spacer.replace("\"desktopSpan\":1", "\"desktopSpan\":1.0")
        }) {
            failsWith(() -> PageDraft.parse("Example", document(invalid), false), Reason.DOCUMENT_STRUCTURE);
        }

        String fourthLevel = group(group(group(spacer)));
        assertThat(PageDraft.parse("Example", document(fourthLevel), false).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(group(fourthLevel)), false), Reason.DOCUMENT_STRUCTURE);

        String sixty = group((spacer + ",").repeat(58) + spacer);
        assertThat(PageDraft.parse("Example", document(sixty), false).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(sixty + "," + spacer), false), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void acceptsTextHeroesAtTopLevelAndInGroupsInBothSchemas() {
        String bilingual = block("hero", "\"title\":{\"en\":\"" + "🌟".repeat(50) + "\",\"ko\":\" " + "가".repeat(98) + " \"}");
        String blocks = block("hero", HERO_TITLE) + "," + group(bilingual);
        var v1 = PageDraft.parse("Example", document(blocks), false);
        var v2 = PageDraft.parse("Example", documentV2(blocks), true);
        assertThat(v1.schemaVersion()).isOne();
        assertThat(v1.documentJson()).isEqualTo(document(blocks));
        assertThat(v2.schemaVersion()).isEqualTo(2);
        assertThat(v2.documentJson()).isEqualTo(documentV2(blocks));
        assertThat(v2.assetIds()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "null", "\"겨울 이야기\"", "{}", "{\"en\":\"Winter\"}", "{\"ko\":null}", "{\"ko\":1}", "{\"ko\":\"\"}",
        "{\"ko\":\" \\u00a0\"}", "{\"ko\":\"\\u0301\\u2800\"}", "{\"ko\":\"<b>겨울</b>\"}", "{\"ko\":\"\\u202e겨울\"}",
        "{\"ko\":\"겨울\",\"en\":null}", "{\"ko\":\"겨울\",\"en\":\" \"}", "{\"ko\":\"겨울\",\"ja\":\"冬\"}"
    })
    void rejectsInvalidLocalizedHeroTitles(String title) {
        String hero = block("hero", "\"title\":" + title);
        failsWith(() -> PageDraft.parse("Example", document(hero), false), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void heroRequiresExactFieldsAndBoundsBothTitleLocales() {
        String hero = block("hero", HERO_TITLE);
        for (String invalid : new String[] {
            "{\"type\":\"hero\",\"desktopSpan\":1,\"mobileSpan\":12}",
            block("hero", HERO_TITLE + ",\"style\":{}"),
            block("hero", HERO_TITLE + ",\"children\":[" + TEXT + "]"),
            hero.replace("\"desktopSpan\":1", "\"desktopSpan\":0"),
            hero.replace("\"mobileSpan\":12", "\"mobileSpan\":13"),
            block("hero", "\"title\":{\"ko\":\"" + "가".repeat(101) + "\"}"),
            block("hero", "\"title\":{\"ko\":\"겨울\",\"en\":\"" + "🌟".repeat(50) + "x\"}")
        }) {
            failsWith(() -> PageDraft.parse("Example", document(invalid), false), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @Test
    void schemaTwoHeroesCollectBothManagedImageFormsAndDeduplicateStandaloneImages() {
        String decorative = block("hero", HERO_TITLE + ",\"image\":{\"assetId\":\"" + ASSET + "\",\"decorative\":true}");
        String meaningful = block("hero", HERO_TITLE + ",\"image\":{\"assetId\":\"" + OTHER_ASSET
            + "\",\"decorative\":false,\"alt\":{\"ko\":\"한복\",\"en\":\"Hanbok\"}}");
        String blocks = decorative + "," + group(meaningful) + "," + image(ASSET);
        var draft = PageDraft.parse("Example", documentV2(blocks), true);
        assertThat(draft.assetIds()).containsExactlyInAnyOrder(UUID.fromString(ASSET), UUID.fromString(OTHER_ASSET));
        assertThat(draft.documentJson()).isEqualTo(documentV2(blocks));
        failsWith(() -> PageDraft.parse("Example", document(decorative), true), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", documentV2(blocks), false), Reason.SCHEMA_VERSION);
    }

    @Test
    void rejectsInvalidHeroImageFieldsAndAccessibilityMetadata() {
        String asset = "\"assetId\":\"" + ASSET + "\"";
        for (String image : new String[] {
            "null", "[]", "{" + asset + "}", "{" + asset + ",\"decorative\":\"true\"}",
            "{\"assetId\":\"" + ASSET.toUpperCase(Locale.ROOT) + "\",\"decorative\":true}",
            "{" + asset + ",\"decorative\":true,\"alt\":null}", "{" + asset + ",\"decorative\":false}",
            "{" + asset + ",\"decorative\":false,\"alt\":{\"ko\":\"한복\"}}",
            "{" + asset + ",\"decorative\":true,\"desktopSpan\":12}",
            "{\"url\":\"https://example.com/a.png\",\"decorative\":true}"
        }) {
            String hero = block("hero", HERO_TITLE + ",\"image\":" + image);
            failsWith(() -> PageDraft.parse("Example", documentV2(hero), true), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"story", "detail"})
    void acceptsBothLocalesAndPreservesBodyLineFeedsInEitherSchema(String type) {
        String single = block(type, HERO_TITLE + ",\"body\":{\"ko\":\" 첫 문단\\n두 번째 문단 \"}");
        String maximum = block(type, "\"title\":{\"ko\":\"겨울\",\"en\":\"Winter\"},\"body\":{\"ko\":\""
            + "가".repeat(2047) + "\\n\",\"en\":\"" + "🌟".repeat(1024) + "\"}");
        String blocks = single + "," + group(maximum);
        String v1 = document(blocks);
        String v2 = documentV2(blocks);
        assertThat(PageDraft.parse("Example", v1, false).documentJson()).isEqualTo(v1);
        var draft = PageDraft.parse("Example", v2, true);
        assertThat(draft.documentJson()).isEqualTo(v2);
        assertThat(draft.assetIds()).isEmpty();
        failsWith(() -> PageDraft.parse("Example", v2, false), Reason.SCHEMA_VERSION);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "null", "\"본문\"", "{\"en\":\"Body\"}", "{\"ko\":1}", "{\"ko\":\"\"}", "{\"ko\":\" \\n\\u00a0\\u0301\\u2800\"}",
        "{\"ko\":\"앞\\r뒤\"}", "{\"ko\":\"앞\\t뒤\"}", "{\"ko\":\"앞\\u202e뒤\"}", "{\"ko\":\"본문\\ud800\"}",
        "{\"ko\":\"<b>본문</b>\"}", "{\"ko\":\"본문\",\"en\":null}", "{\"ko\":\"본문\",\"en\":\" \\n\"}", "{\"ko\":\"본문\",\"ja\":\"本文\"}"
    })
    void rejectsInvalidLocalizedBody(String body) {
        for (String type : new String[] {"story", "detail"}) {
            String block = block(type, HERO_TITLE + ",\"body\":" + body);
            failsWith(() -> PageDraft.parse("Example", document(block), false), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"story", "detail"})
    void localizedBodyBlocksRequireExactFieldsAndAllowLineFeedsOnlyInBody(String type) {
        String body = "\"body\":{\"ko\":\"본문\"}";
        for (String invalid : new String[] {
            block(type, HERO_TITLE),
            block(type, body),
            block(type, HERO_TITLE + "," + body + ",\"style\":{}"),
            block(type, HERO_TITLE + "," + body + ",\"children\":[]"),
            block(type, HERO_TITLE + "," + body).replace("\"mobileSpan\":12", "\"mobileSpan\":13"),
            block(type, "\"title\":{\"ko\":\"겨울\\n이야기\"}," + body),
            block(type, HERO_TITLE + ",\"body\":{\"ko\":\"" + "가".repeat(2049) + "\"}"),
            block(type, HERO_TITLE + ",\"body\":{\"ko\":\"본문\",\"en\":\"" + "🌟".repeat(1024) + "x\"}")
        }) {
            failsWith(() -> PageDraft.parse("Example", document(invalid), false), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"story", "detail"})
    void localizedBodyImagesRequireWritableSchemaTwoAndReuseManagedImageValidation(String type) {
        String text = HERO_TITLE + ",\"body\":{\"ko\":\"본문\"}";
        String image = ",\"image\":{\"assetId\":\"" + ASSET + "\",\"decorative\":true}";
        String withImage = block(type, text + image);
        String v2 = documentV2(group(withImage) + "," + image(ASSET));
        assertThat(PageDraft.parse("Example", v2, true).assetIds()).containsExactly(UUID.fromString(ASSET));
        failsWith(() -> PageDraft.parse("Example", document(withImage), true), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", v2, false), Reason.SCHEMA_VERSION);
        String invalid = block(type, text + image.replace("\"decorative\":true", "\"decorative\":false"));
        failsWith(() -> PageDraft.parse("Example", documentV2(invalid), true), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void schemaTwoAcceptsDecorativeImagesAtTopLevelAndInsideGroupsAndCollectsAssetIds() {
        var product = block("product", "\"productId\":\"7\"");
        String json = documentV2(image(ASSET) + "," + TEXT + "," + group(image(OTHER_ASSET) + "," + image(ASSET) + "," + product));
        var draft = PageDraft.parse("이미지 Page", json, true);
        assertThat(draft.schemaVersion()).isEqualTo(2);
        assertThat(draft.documentJson()).isEqualTo(json);
        assertThat(draft.assetIds()).containsExactlyInAnyOrder(UUID.fromString(ASSET), UUID.fromString(OTHER_ASSET));
        assertThat(draft.productIds()).containsExactly(7L);
        assertThat(draft.lookIds()).isEmpty();

        var withoutImages = PageDraft.parse("Example", documentV2(TEXT), true);
        assertThat(withoutImages.schemaVersion()).isEqualTo(2);
        assertThat(withoutImages.assetIds()).isEmpty();
        assertThat(PageDraft.parse("Example", documentV2(""), true).schemaVersion()).isEqualTo(2);
    }

    @Test
    void schemaTwoAcceptsMeaningfulImagesWithKoreanAndEnglishAltBesideDecorativeOnes() {
        String json = documentV2(image(ASSET) + "," + group(meaningful(OTHER_ASSET, "\"ko\":\"겨울 생활한복 앞모습\",\"en\":\"Front view of a winter hanbok\"")));
        var draft = PageDraft.parse("이미지 Page", json, true);
        assertThat(draft.schemaVersion()).isEqualTo(2);
        // 원문을 그대로 저장한다 — 대체 텍스트도 다시 직렬화하지 않는다
        assertThat(draft.documentJson()).isEqualTo(json);
        assertThat(draft.assetIds()).containsExactlyInAnyOrder(UUID.fromString(ASSET), UUID.fromString(OTHER_ASSET));

        // 키 순서는 자유이고, 안쪽 공백과 다국어 · 보조 평면 문자 · 꺾쇠가 아닌 기호는 받는다
        for (String alt : new String[] {
            "\"en\":\"Hanbok\",\"ko\":\"한복\"",
            "\"ko\":\"앞 모습\\u3000뒷 모습\",\"en\":\"a & b \\\"quoted\\\"\"",
            "\"ko\":\"日本語・中文 😀\",\"en\":\"Ünïcödé — façade\"",
            "\"ko\":\"가\",\"en\":\"A\"",
            // 보이는 글자가 있으면 채움 문자 · 결합 기호가 섞여도 받는다. 안쪽 U+2028 은 제목 · 텍스트와 같이 받는다
            "\"ko\":\"한\\u3164복\",\"en\":\"e\\u0301\"",
            "\"ko\":\"앞\\u2028뒤\",\"en\":\"front\\u2029back\""
        }) {
            assertThat(PageDraft.parse("Example", documentV2(meaningful(ASSET, alt)), true).assetIds()).containsExactly(UUID.fromString(ASSET));
        }
    }

    @Test
    void altTextAllowsOneToOneHundredSixtyUtf16UnitsInEachLanguage() {
        for (String max : new String[] {"가".repeat(160), "a".repeat(160), "😀".repeat(80)}) {
            assertThat(PageDraft.parse("Example", documentV2(meaningful(ASSET, alt(max, "en"))), true).schemaVersion()).isEqualTo(2);
            assertThat(PageDraft.parse("Example", documentV2(meaningful(ASSET, alt("국문", max))), true).schemaVersion()).isEqualTo(2);
        }
        for (String over : new String[] {"가".repeat(161), "a".repeat(161), "😀".repeat(80) + "a"}) {
            failsWith(() -> PageDraft.parse("Example", documentV2(meaningful(ASSET, alt(over, "en"))), true), Reason.DOCUMENT_STRUCTURE);
            failsWith(() -> PageDraft.parse("Example", documentV2(meaningful(ASSET, alt("국문", over))), true), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "",
        " ",
        "   ",
        "\\u3000",
        "\\u00A0",
        " 앞 공백",
        "뒤 공백 ",
        "\\u3000전각 공백",
        "줄 바꿈 없는 공백\\u00A0",
        "줄\\n바꿈",
        "\\t탭",
        "<script>",
        "\\u003cb\\u003e",
        "a > b",
        "\\u202E뒤집기",
        "보이지 않는\\u200B문자",
        "\\uD800",
        "끝\\u0000",
        // 빈칸으로 그려지는 문자 · 결합 기호만으로 된 값 — 필수 대체 텍스트를 사실상 비운다
        "\\u3164",
        "\\u115F\\u1160",
        "\\uFFA0",
        "\\u2800\\u2800",
        "\\u0301",
        "\\u3164\\u0301"
    })
    void altTextRejectsBlankPaddedAndUnsafeValuesInEitherLanguage(String value) {
        failsWith(() -> PageDraft.parse("Example", documentV2(meaningful(ASSET, alt(value, "en"))), true), Reason.DOCUMENT_STRUCTURE);
        failsWith(() -> PageDraft.parse("Example", documentV2(meaningful(ASSET, alt("국문", value))), true), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void imageAcceptsOnlyDecorativeWithoutAltOrMeaningfulWithBothLanguages() {
        String asset = "\"assetId\":\"" + ASSET + "\"";
        String bilingual = "\"alt\":{\"ko\":\"설명\",\"en\":\"Description\"}";
        for (String invalid : new String[] {
            // 장식 여부는 명시해야 하고, 장식 이미지는 대체 텍스트를 두지 않는다
            block("image", asset + "," + bilingual),
            block("image", asset + ",\"decorative\":true," + bilingual),
            block("image", asset + ",\"decorative\":true,\"alt\":null"),
            block("image", asset + ",\"decorative\":true,\"alt\":{}"),
            // 의미 있는 이미지는 국문 · 영문 대체 텍스트 객체가 반드시 있어야 한다
            block("image", asset + ",\"decorative\":false"),
            block("image", asset + ",\"decorative\":false,\"alt\":null"),
            block("image", asset + ",\"decorative\":false,\"alt\":\"설명\""),
            block("image", asset + ",\"decorative\":false,\"alt\":[\"설명\",\"Description\"]"),
            block("image", asset + ",\"decorative\":false,\"alt\":{}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\"}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"en\":\"Description\"}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"en\":null}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"en\":1}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"en\":[\"Description\"]}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"en\":{\"text\":\"Description\"}}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"en\":\"Description\",\"ja\":\"説明\"}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"EN\":\"Description\"}"),
            block("image", asset + ",\"decorative\":false,\"alt\":{\"ko\":\"설명\",\"ko\":\"설명\",\"en\":\"Description\"}"),
            block("image", asset + ",\"decorative\":false," + bilingual + ",\"title\":\"설명\""),
            block("image", asset + ",\"decorative\":false," + bilingual + "," + bilingual),
            block("image", "\"decorative\":false," + bilingual),
            block("image", asset + ",\"decorative\":\"false\"," + bilingual),
            block("image", asset + ",\"decorative\":0," + bilingual),
            block("image", asset + ",\"decorative\":null," + bilingual),
            meaningful(ASSET, "\"ko\":\"설명\",\"en\":\"Description\"").replace("\"mobileSpan\":12", "\"mobileSpan\":0")
        }) {
            failsWith(() -> PageDraft.parse("Example", documentV2(invalid), true), Reason.DOCUMENT_STRUCTURE);
        }
        // 스키마 1은 대체 텍스트가 있어도 이미지 블록을 받지 않는다
        failsWith(() -> PageDraft.parse("Example", document(meaningful(ASSET, "\"ko\":\"설명\",\"en\":\"Description\"")), true),
            Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void schemaTwoImageRequiresExactlyItsFields() {
        String asset = "\"assetId\":\"" + ASSET + "\"";
        for (String invalid : new String[] {
            block("image", asset),
            block("image", asset + ",\"decorative\":null"),
            block("image", asset + ",\"decorative\":\"true\""),
            block("image", asset + ",\"decorative\":1"),
            block("image", asset + ",\"decorative\":true,\"alt\":\"설명\""),
            block("image", asset + ",\"decorative\":false,\"alt\":\"설명\""),
            block("image", asset + ",\"decorative\":true,\"url\":\"https://example.com/a.png\""),
            block("image", "\"decorative\":true"),
            block("image", "\"assetId\":null,\"decorative\":true"),
            "{\"type\":\"image\",\"desktopSpan\":1," + asset + ",\"decorative\":true}",
            image(ASSET).replace("\"desktopSpan\":1", "\"desktopSpan\":0"),
            image(ASSET).replace("\"mobileSpan\":12", "\"mobileSpan\":13"),
            image(ASSET).replace("\"desktopSpan\":1", "\"desktopSpan\":1.5")
        }) {
            failsWith(() -> PageDraft.parse("Example", documentV2(invalid), true), Reason.DOCUMENT_STRUCTURE);
        }
        assertThat(PageDraft.parse("Example", documentV2(image(ASSET).replace("\"desktopSpan\":1", "\"desktopSpan\":12")), true).assetIds())
            .containsExactly(UUID.fromString(ASSET));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "\"0E7B3A9C-5D21-4F6A-8B3E-2C1D9F0A7B64\"",
        "\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7B64\"",
        "\"0e7b3a9c5d214f6a8b3e2c1d9f0a7b64\"",
        "\"{0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64}\"",
        "\"e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64\"",
        "\"0-0-0-0-0\"",
        "\" 0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64\"",
        "\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64 \"",
        "\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b6g\"",
        "\"\"",
        "1",
        "true",
        "[\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64\"]",
        "{\"id\":\"0e7b3a9c-5d21-4f6a-8b3e-2c1d9f0a7b64\"}"
    })
    void schemaTwoImageRequiresALowercaseCanonicalUuidString(String assetId) {
        String json = documentV2(block("image", "\"assetId\":" + assetId + ",\"decorative\":true"));
        failsWith(() -> PageDraft.parse("Example", json, true), Reason.DOCUMENT_STRUCTURE);
    }

    @Test
    void imageBlocksCountTowardTheSixtyBlockLimit() {
        String sixty = (image(ASSET) + ",").repeat(29) + (TEXT + ",").repeat(30) + image(OTHER_ASSET);
        assertThat(PageDraft.parse("Example", documentV2(sixty), true).assetIds()).hasSize(2);
        failsWith(() -> PageDraft.parse("Example", documentV2(image(ASSET) + "," + sixty), true), Reason.DOCUMENT_STRUCTURE);
        String grouped = group((image(ASSET) + ",").repeat(58) + image(ASSET));
        assertThat(PageDraft.parse("Example", documentV2(grouped), true).assetIds()).hasSize(1);
        failsWith(() -> PageDraft.parse("Example", documentV2(grouped + "," + image(ASSET)), true), Reason.DOCUMENT_STRUCTURE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"0\"", "\"-1\"", "\"01\"", "\"+1\"", "9007199254740993", "\"9223372036854775808\""})
    void rejectsReferenceIdentifiersOutsideCanonicalPositiveLongStrings(String id) {
        for (String reference : new String[] {"product", "look"}) {
            failsWith(() -> PageDraft.parse("Example", document(block(reference, "\"" + reference + "Id\":" + id)), false), Reason.DOCUMENT_STRUCTURE);
        }
    }

    @Test
    void rejectsUnsupportedTypesMarkupAttributesGridAndUnsafeRichText() {
        for (String invalid : new String[] {
            block("html", "\"html\":\"<script>\""),
            block("text", "\"runs\":[],\"onClick\":\"alert(1)\""),
            TEXT.replace("\"mobileSpan\":12", "\"mobileSpan\":13"),
            TEXT.replace("\"desktopSpan\":1", "\"desktopSpan\":1.0"),
            TEXT.replace("예시 & sample", "<script>"),
            TEXT.replace("예시 & sample", "\\u003cscript\\u003e"),
            TEXT.replace("예시 & sample", "\\u202E"),
            TEXT.replace("예시 & sample", "\\uD800"),
            TEXT.replace("\"italic\"", "\"link\""),
            TEXT.replace("\"italic\"", "\"bold\""),
            block("group", "\"children\":[]")
        }) {
            failsWith(() -> PageDraft.parse("Example", document(invalid), false), Reason.DOCUMENT_STRUCTURE);
        }
        failsWith(() -> PageDraft.parse("<b>Example</b>", EMPTY, false), Reason.TITLE);
        failsWith(() -> PageDraft.parse("a".repeat(101), EMPTY, false), Reason.TITLE);
    }

    @Test
    void boundsDocumentByUtf8BytesAndCountsBlocksAcrossTheTree() {
        String full = EMPTY + " ".repeat(65536 - EMPTY.length());
        assertThat(PageDraft.parse("Example", full, false).documentJson()).isEqualTo(full);
        failsWith(() -> PageDraft.parse("Example", full + " ", false), Reason.DOCUMENT_SIZE);

        String unicode = TEXT.replace("예시 & sample", "가".repeat(2048));
        String large = document((unicode + ",").repeat(10) + unicode);
        assertThat(large.length()).isLessThan(65536);
        assertThat(large.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(65536);
        failsWith(() -> PageDraft.parse("Example", large, false), Reason.DOCUMENT_SIZE);

        String sixty = (TEXT + ",").repeat(59) + TEXT;
        assertThat(PageDraft.parse("Example", document(sixty), false).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(TEXT + "," + sixty), false), Reason.DOCUMENT_STRUCTURE);

        String fourthLevel = group(group(group(TEXT)));
        assertThat(PageDraft.parse("Example", document(fourthLevel), false).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(group(fourthLevel)), false), Reason.DOCUMENT_STRUCTURE);
    }

    private static String group(String child) {
        return block("group", "\"children\":[" + child + "]");
    }

    private static String block(String type, String fields) {
        return "{\"type\":\"" + type + "\",\"desktopSpan\":1,\"mobileSpan\":12," + fields + "}";
    }

    private static String image(String assetId) {
        return block("image", "\"assetId\":\"" + assetId + "\",\"decorative\":true");
    }

    private static String meaningful(String assetId, String altFields) {
        return block("image", "\"assetId\":\"" + assetId + "\",\"decorative\":false,\"alt\":{" + altFields + "}");
    }

    /** JSON 문자열 리터럴 안에 그대로 넣는 값. 테스트 값의 {@code \\uXXXX} 이스케이프는 JSON 이 해석한다. */
    private static String alt(String ko, String en) {
        return "\"ko\":\"" + ko + "\",\"en\":\"" + en + "\"";
    }

    private static String document(String blocks) {
        return "{\"schemaVersion\":1,\"blocks\":[" + blocks + "]}";
    }

    private static String documentV2(String blocks) {
        return "{\"schemaVersion\":2,\"blocks\":[" + blocks + "]}";
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
