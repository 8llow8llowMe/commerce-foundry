package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.ApprovedImage;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.Result;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.domainlayer.sizechart.adapter.out.storage.SizeChartImageStorageAdapter;
import com.commercefoundry.domainlayer.sizechart.application.model.SizeChartImageSourceRejection;
import com.commercefoundry.domainlayer.sizechart.application.service.processor.SizeChartImageSourceProcessor;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.storage.client.ObjectStorageClient;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class ProductDetailImageReferenceRewriterTest {

    private static final String BASE = "https://cdn.example.com";
    private static final String KEY = "products/migrated/" + "a".repeat(64) + ".png";
    private static final String URL = BASE + "/" + KEY;
    private static final String SOURCE = "https://shop.example.org/chart.png";
    private static final String OTHER_SOURCE = "https://shop.example.org/other.png";
    private static final ApprovedImage APPROVED = new ApprovedImage(KEY, URL);

    private final MediaUrlPolicy mediaUrls = MediaUrlPolicy.of(BASE);
    private final ProductDetailImageReferenceRewriter rewriter = new ProductDetailImageReferenceRewriter(mediaUrls);

    @Test
    void rewritesOnlyMatchedImageSrcValuesInTheOriginalHtml() {
        String html = """
            <p>합성 치수표</p><!-- <img src='%1$s'> -->
            <a href='%1$s'>원본</a>
            <IMG  data-src='%1$s' SRC = '%1$s?b=1&amp;c=2' alt="abc">
            <img src=%1$s><img src="%1$s">
            <img src="https://shop.example.org/chart.png?not=matched">
            <span data-src='%1$s'>%1$s</span>
            """.formatted(SOURCE);
        String expected = """
            <p>합성 치수표</p><!-- <img src='%1$s'> -->
            <a href='%1$s'>원본</a>
            <IMG  data-src='%1$s' SRC = '%2$s' alt="abc">
            <img src="%2$s"><img src="%2$s">
            <img src="https://shop.example.org/chart.png?not=matched">
            <span data-src='%1$s'>%1$s</span>
            """.formatted(SOURCE, URL);

        var result = rewriter.rewrite(html, Map.of(SOURCE, APPROVED, SOURCE + "?b=1&c=2", APPROVED));

        assertThat(result).isEqualTo(new Result(expected, 3, 1));
        assertThat(result.toString()).doesNotContain(SOURCE, URL, KEY);
    }

    @Test
    void missingApprovalLeavesTheReferenceAndRetryOnlyRewritesNewlyApprovedImages() {
        String html = "<img src='" + SOURCE + "'><img src='" + OTHER_SOURCE + "'>";
        assertThat(rewriter.rewrite(html, Map.of())).isEqualTo(new Result(html, 0, 2));

        var first = rewriter.rewrite(html, Map.of(SOURCE, APPROVED));
        assertThat(first).isEqualTo(new Result("<img src='" + URL + "'><img src='" + OTHER_SOURCE + "'>", 1, 1));
        assertThat(rewriter.rewrite(first.html(), Map.of(SOURCE, APPROVED))).isEqualTo(new Result(first.html(), 0, 1));

        var retried = rewriter.rewrite(first.html(), Map.of(SOURCE, APPROVED, OTHER_SOURCE, APPROVED));
        assertThat(retried).isEqualTo(new Result("<img src='" + URL + "'><img src='" + URL + "'>", 1, 0));
    }

    @Test
    void publicPrefixAloneDoesNotMarkAReferenceAsMigrated() {
        String source = BASE + "/uploads/not-yet-migrated.png";
        String html = "<img src='" + source + "'>";

        assertThat(rewriter.rewrite(html, Map.of())).isEqualTo(new Result(html, 0, 1));
        assertThat(rewriter.rewrite(html, Map.of(source, APPROVED)))
            .isEqualTo(new Result("<img src='" + URL + "'>", 1, 0));
    }

    @ParameterizedTest
    @MethodSource("invalidApprovals")
    void rejectsAnInvalidApprovalWithoutReturningPartiallyRewrittenHtml(String key, String url) {
        String html = "<img src='" + SOURCE + "'><img src='" + OTHER_SOURCE + "'>";

        assertThatThrownBy(() -> rewriter.rewrite(html, Map.of(SOURCE, APPROVED, OTHER_SOURCE, new ApprovedImage(key, url))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("이관 이미지의 관리 키와 공개 주소가 일치하지 않습니다.");
        assertThat(rewriter.rewrite(html, Map.of(SOURCE, APPROVED, OTHER_SOURCE, APPROVED)).replacedReferences()).isEqualTo(2);
    }

    private static Stream<Arguments> invalidApprovals() {
        String otherKey = "products/migrated/" + "b".repeat(64) + ".png";
        String legacyKey = "products/42/7.png";
        return Stream.of(
            Arguments.of(KEY, "https://external.example.org/" + KEY),
            Arguments.of(KEY, BASE + "/" + otherKey),
            Arguments.of(KEY, URL + "?variant=1"),
            Arguments.of(KEY, BASE + "/" + KEY.replace(".png", "%2Epng")),
            Arguments.of(legacyKey, BASE + "/" + legacyKey),
            Arguments.of(KEY.replace(".png", ".gif"), URL.replace(".png", ".gif"))
        );
    }

    @Test
    void sanitizedOutputBecomesAnEligibleSizeChartSourceWithoutReadingObjects() {
        var rewritten = rewriter.rewrite("<img src='" + SOURCE + "' onload='example()'><img src='" + OTHER_SOURCE + "'>",
            Map.of(SOURCE, APPROVED));
        var sanitized = new ProductDescriptionSanitizer().sanitize(rewritten.html());
        assertThat(sanitized.html()).doesNotContain("onload");

        var storage = mock(ObjectStorageClient.class);
        when(storage.publicUrlOf(KEY)).thenReturn(URL);
        var sourceProcessor = new SizeChartImageSourceProcessor(new SizeChartImageStorageAdapter(storage, mediaUrls));
        var product = mock(Product.class);
        when(product.id()).thenReturn(19L);
        when(product.descriptionHtml()).thenReturn(sanitized.html());

        var sources = sourceProcessor.sources(19L, product, List.of());

        assertThat(sources).hasSize(2);
        assertThat(sources.getFirst().eligible()).isTrue();
        assertThat(sources.getFirst().sourceId()).startsWith("DESC-");
        assertThat(sources.getFirst().previewUrl()).isEqualTo(URL);
        assertThat(sources.getLast().rejection()).isEqualTo(SizeChartImageSourceRejection.EXTERNAL_IMAGE);
        verify(storage).publicUrlOf(KEY);
        verifyNoMoreInteractions(storage);
    }
}
