package com.commercefoundry.domainlayer.pagedocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.pagedocument.domain.model.Page;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDocumentException.Reason;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageDraft;
import com.commercefoundry.domainlayer.pagedocument.domain.model.PageSlug;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PageDocumentDomainTest {
    private static final String EMPTY = "{\"schemaVersion\":1,\"blocks\":[]}";
    private static final String TEXT = block("text", "\"runs\":[{\"text\":\"예시 & sample\",\"marks\":[\"bold\",\"italic\"]}]");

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
        var draft = PageDraft.parse("예시 Winter", json);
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
        failsWith(() -> PageDraft.parse("Example", json), Reason.DOCUMENT_STRUCTURE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "0", "1.0", "\"1\"", "4294967297"})
    void rejectsUnsupportedSchemaVersion(String version) {
        String json = "{\"schemaVersion\":" + version + ",\"blocks\":[]}";
        failsWith(() -> PageDraft.parse("Example", json), Reason.SCHEMA_VERSION);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"0\"", "\"-1\"", "\"01\"", "\"+1\"", "9007199254740993", "\"9223372036854775808\""})
    void rejectsReferenceIdentifiersOutsideCanonicalPositiveLongStrings(String id) {
        for (String reference : new String[] {"product", "look"}) {
            failsWith(() -> PageDraft.parse("Example", document(block(reference, "\"" + reference + "Id\":" + id))), Reason.DOCUMENT_STRUCTURE);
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
            failsWith(() -> PageDraft.parse("Example", document(invalid)), Reason.DOCUMENT_STRUCTURE);
        }
        failsWith(() -> PageDraft.parse("<b>Example</b>", EMPTY), Reason.TITLE);
        failsWith(() -> PageDraft.parse("a".repeat(101), EMPTY), Reason.TITLE);
    }

    @Test
    void boundsDocumentByUtf8BytesAndCountsBlocksAcrossTheTree() {
        String full = EMPTY + " ".repeat(65536 - EMPTY.length());
        assertThat(PageDraft.parse("Example", full).documentJson()).isEqualTo(full);
        failsWith(() -> PageDraft.parse("Example", full + " "), Reason.DOCUMENT_SIZE);

        String unicode = TEXT.replace("예시 & sample", "가".repeat(2048));
        String large = document((unicode + ",").repeat(10) + unicode);
        assertThat(large.length()).isLessThan(65536);
        assertThat(large.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(65536);
        failsWith(() -> PageDraft.parse("Example", large), Reason.DOCUMENT_SIZE);

        String sixty = (TEXT + ",").repeat(59) + TEXT;
        assertThat(PageDraft.parse("Example", document(sixty)).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(TEXT + "," + sixty)), Reason.DOCUMENT_STRUCTURE);

        String fourthLevel = group(group(group(TEXT)));
        assertThat(PageDraft.parse("Example", document(fourthLevel)).schemaVersion()).isOne();
        failsWith(() -> PageDraft.parse("Example", document(group(fourthLevel))), Reason.DOCUMENT_STRUCTURE);
    }

    private static String group(String child) {
        return block("group", "\"children\":[" + child + "]");
    }

    private static String block(String type, String fields) {
        return "{\"type\":\"" + type + "\",\"desktopSpan\":1,\"mobileSpan\":12," + fields + "}";
    }

    private static String document(String blocks) {
        return "{\"schemaVersion\":1,\"blocks\":[" + blocks + "]}";
    }

    private static void failsWith(Runnable action, Reason reason) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PageDocumentException.class,
            exception -> assertThat(exception.reason()).isEqualTo(reason));
    }
}
