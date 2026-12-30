package com.commercefoundry.domainlayer.product.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageSourcesInfo;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageSourcesInfo.Source;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageBodyRewriteProcessor.Rewritten;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.global.properties.ProductDetailImageMigrationProperties;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** 합성 주소만 쓴다. 치환기 · 정제기는 실제 구현이고 스토리지 포트만 대신한다. */
@ExtendWith(OutputCaptureExtension.class)
class ProductDetailImageBodyRewriteProcessorTest {

    private static final String MEDIA = "https://media.example.test";
    private static final String FIRST = "https://images.example.com/first.jpg?a=1&b=2";
    private static final String FIRST_HTML = "https://images.example.com/first.jpg?a=1&amp;b=2";
    private static final String SECOND = "https://images.example.com/second.png";
    private static final String KEY = "products/migrated/" + "a".repeat(64) + ".jpg";
    private static final String OTHER_KEY = "products/migrated/" + "b".repeat(64) + ".png";
    private static final String MANAGED = MEDIA + "/" + KEY;
    private static final Duration BUDGET = Duration.ofSeconds(60);

    private final ProductDetailImageStoragePort storage = mock(ProductDetailImageStoragePort.class);
    private final AtomicLong nanos = new AtomicLong();
    private final ProductDetailImageBodyRewriteProcessor processor = processor(true, MEDIA);

    @Test
    @DisplayName("출처는 국문 · 영문에서 처음 나온 순서로 한 번씩이다 — 우리 공개 이미지는 빼고, https 가 아닌 주소는 미해결로만 센다")
    void collectsExternalHttpsSourcesOnceInOrder() {
        String html = img(" " + FIRST_HTML + " ") + img(MANAGED) + img(MEDIA + "/products/media/1/plain.jpg") + img("//images.example.com/x.jpg")
            + img("http://images.example.com/x.jpg") + img("data:image/png;base64,AAAA") + img("") + "<a href='https://images.example.com/link.jpg'>a</a>";
        String htmlEn = img(SECOND) + img(FIRST_HTML);

        ProductDetailImageSourcesInfo info = processor.collectSources(product(html, htmlEn));

        assertThat(info.productId()).isEqualTo(7301L);
        assertThat(info.version()).isEqualTo(3L);
        assertThat(info.sources()).containsExactly(new Source(sha(FIRST), FIRST), new Source(sha(SECOND), SECOND));
        // FIRST 2 · SECOND 1 · https 가 아닌 주소 3
        assertThat(info.unresolvedReferences()).isEqualTo(6);
        assertThat(info.truncated()).isFalse();
        assertThat(info.toString() + info.sources()).doesNotContain("images.example.com", sha(FIRST));
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("원본 해시는 앞뒤 공백을 지운 주소(UTF-8)의 SHA-256 소문자 16진수다")
    void hashesTheStrippedSource() {
        assertThat(ProductDetailImageBodyRewriteProcessor.sourceSha256("test")).isEqualTo("9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08");
        assertThat(processor.collectSources(product(img("\n " + SECOND + "\t"), img(SECOND))).sources()).containsExactly(new Source(sha(SECOND), SECOND));
    }

    @Test
    @DisplayName("고유 출처 100건 · 2048자를 넘으면 빼고 truncated 로 알린다 — 빠진 참조도 미해결로 센다")
    void reportsTruncation() {
        String hundred = IntStream.range(0, 100).mapToObj(index -> img("https://images.example.com/" + index + ".jpg")).collect(Collectors.joining());
        String longest = "https://images.example.com/" + "a".repeat(2_048 - "https://images.example.com/".length());

        assertThat(processor.collectSources(product(hundred + img("https://images.example.com/0.jpg"), null)))
            .satisfies(info -> assertThat(info.sources()).hasSize(100))
            .satisfies(info -> assertThat(info.unresolvedReferences()).isEqualTo(101))
            .satisfies(info -> assertThat(info.truncated()).isFalse());
        assertThat(processor.collectSources(product(hundred, img(SECOND))))
            .satisfies(info -> assertThat(info.sources()).hasSize(100).extracting(Source::source).doesNotContain(SECOND))
            .satisfies(info -> assertThat(info.unresolvedReferences()).isEqualTo(101))
            .satisfies(info -> assertThat(info.truncated()).isTrue());
        assertThat(processor.collectSources(product(img(longest), null)))
            .satisfies(info -> assertThat(info.sources()).hasSize(1))
            .satisfies(info -> assertThat(info.truncated()).isFalse());
        assertThat(processor.collectSources(product(img(longest + "a"), null)))
            .satisfies(info -> assertThat(info.sources()).isEmpty())
            .satisfies(info -> assertThat(info.unresolvedReferences()).isOne())
            .satisfies(info -> assertThat(info.truncated()).isTrue());
    }

    @Test
    @DisplayName("국문 · 영문의 승인 참조를 모두 바꾸고 같은 키는 한 번만 확인한다 — 같은 승인으로 다시 돌리면 0건이고 스토리지를 읽지 않는다")
    void replacesBothBodiesAndConvergesOnRerun() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        var approvals = Map.of(sha(FIRST), KEY, sha(SECOND), KEY, sha("https://images.example.com/absent.jpg"), OTHER_KEY);

        Rewritten rewritten = processor.rewrite(product("<p>국문</p>" + img(FIRST_HTML) + img(FIRST_HTML), img(SECOND)), approvals);

        assertThat(rewritten.html()).startsWith("<p>국문</p>").contains(MANAGED).doesNotContain("images.example.com");
        assertThat(rewritten.htmlEn()).contains(MANAGED).doesNotContain("images.example.com");
        assertThat(rewritten.replacedReferences()).isEqualTo(3);
        // 관리 키가 같아도 승인한 원본이 둘이면 둘로 센다.
        assertThat(rewritten.replacedImages()).isEqualTo(2);
        assertThat(rewritten.unresolvedReferences()).isZero();
        assertThat(rewritten.unconfirmedReferences()).isZero();
        assertThat(rewritten.sanitized()).isFalse();
        assertThat(rewritten.toString()).doesNotContain("http", KEY, "국문");
        verify(storage).confirm(KEY);
        verify(storage, never()).confirm(OTHER_KEY);

        Rewritten again = processor.rewrite(product(rewritten.html(), rewritten.htmlEn()), approvals);

        assertThat(again).isEqualTo(new Rewritten(rewritten.html(), rewritten.htmlEn(), 0, 0, 0, 0, false));
        verify(storage).confirm(KEY);
    }

    @Test
    @DisplayName("바뀐 이미지 수는 원본마다 한 번이다 — 같은 원본이 국문에 두 번, 영문에 한 번 나오면 참조 3 · 이미지 1 이다")
    void countsEachReplacedSourceOnceAcrossBothBodies() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));

        Rewritten rewritten = processor.rewrite(product(img(FIRST_HTML) + img(" " + FIRST_HTML), img(FIRST_HTML)), Map.of(sha(FIRST), KEY));

        assertThat(rewritten.replacedReferences()).isEqualTo(3);
        assertThat(rewritten.replacedImages()).isOne();
    }

    @Test
    @DisplayName("img[src] 가 아닌 data-src · srcset · 링크는 승인이 있어도 바꾸지 않고, 바꾼 참조가 없는 본문은 정제하지 않은 원문 그대로다")
    void leavesOtherAttributesAndUntouchedBodies() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        String untouched = "<img data-src='" + SECOND + "' srcset='" + SECOND + " 2x'><a href='" + SECOND + "'>a</a><script>1</script>" + img("//images.example.com/x.jpg");

        Rewritten rewritten = processor.rewrite(product(img(FIRST_HTML), untouched), Map.of(sha(FIRST), KEY, sha(SECOND), OTHER_KEY));

        assertThat(rewritten.htmlEn()).isEqualTo(untouched);
        assertThat(rewritten.replacedReferences()).isOne();
        assertThat(rewritten.unresolvedReferences()).isOne();
        assertThat(rewritten.sanitized()).isFalse();
        verify(storage, never()).confirm(OTHER_KEY);
    }

    @Test
    @DisplayName("바꾼 본문은 저장 전에 정제한다 — 관리 이미지와 남은 원본은 그대로이고, 다른 것이 빠지면 sanitized 다")
    void sanitizesReplacedBodyAndKeepsImages() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        String html = "<picture><source srcset='" + SECOND + "'>" + img(FIRST_HTML) + "</picture><table><tbody><tr><td>" + img(FIRST_HTML)
            + "</td></tr></tbody></table><script>alert(1)</script>" + img(SECOND) + img("http://images.example.com/x.jpg") + img(SECOND);

        Rewritten rewritten = processor.rewrite(product(html, null), Map.of(sha(FIRST), KEY));

        assertThat(rewritten.html().split("src=\"" + MANAGED + "\"", -1)).hasSize(3);
        assertThat(rewritten.html()).contains(SECOND).doesNotContain("script", "picture", "srcset");
        assertThat(rewritten.htmlEn()).isNull();
        assertThat(rewritten.sanitized()).isTrue();
        assertThat(rewritten.replacedReferences()).isEqualTo(2);
        assertThat(rewritten.unresolvedReferences()).isEqualTo(3);
        assertThat(processor.collectSources(product(rewritten.html(), null)))
            .satisfies(info -> assertThat(info.unresolvedReferences()).isEqualTo(rewritten.unresolvedReferences()))
            .satisfies(info -> assertThat(info.sources()).containsExactly(new Source(sha(SECOND), SECOND)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"//images.example.com/x.jpg", "data:image/png;base64,AAAA", "/relative/x.jpg", "HTTPS://Images.example.com/A.jpg"})
    @DisplayName("정제가 남은 원본 이미지를 지우거나 주소를 바꾸면 저장하지 않도록 거절한다 — 정제본을 한 번 저장한 본문이면 받는다")
    void rejectsWhenSanitizingWouldLoseRemainingImage(String remaining, CapturedOutput output) {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        var approvals = Map.of(sha(FIRST), KEY);
        String html = img(FIRST_HTML) + img(remaining);

        rejected(() -> processor.rewrite(product(html, null), approvals), ProductDetailImageErrorCode.REPLACEMENT_REJECTED);
        rejected(() -> processor.rewrite(product(null, html), approvals), ProductDetailImageErrorCode.REPLACEMENT_REJECTED);
        assertThat(output.getAll()).contains("code=PRODUCT_DETAIL_IMAGE_003, reason=SANITIZER_CHANGED_REMAINING_SOURCES").doesNotContain("images.example.com", KEY);

        String savedByAdmin = new ProductDescriptionSanitizer().sanitize(html).html();
        assertThat(processor.rewrite(product(savedByAdmin, null), approvals).replacedReferences()).isOne();
        // 바꿀 것이 없으면 정제도 거절도 없다.
        assertThat(processor.rewrite(product(img(remaining), null), approvals).html()).isEqualTo(img(remaining));
    }

    @Test
    @DisplayName("정제한 본문에 남은 원본의 해시는 다시 정제해도 같다 — 일부만 바꾼 뒤에도 남은 승인이 그대로 맞는다")
    void remainingSourceHashesSurviveSanitizing() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        var sanitizer = new ProductDescriptionSanitizer();
        String stored = sanitizer.sanitize(img(FIRST_HTML) + img("https://images.example.com/상세 이미지/1.jpg?x=가&amp;y=[1]") + img("HTTPS://Images.example.com/A.jpg")).html();
        var before = processor.collectSources(product(stored, null)).sources();

        Rewritten rewritten = processor.rewrite(product(stored, null), Map.of(sha(FIRST), KEY));

        assertThat(before).hasSize(3);
        assertThat(processor.collectSources(product(rewritten.html(), null)).sources()).isEqualTo(before.subList(1, 3));
    }

    @Test
    @DisplayName("확정된 부재 · 불일치는 그 참조만 원문으로 두고 나머지를 바꾼다")
    void keepsOriginalForConfirmedAbsence() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        given(storage.confirm(OTHER_KEY)).willReturn(Optional.empty());

        Rewritten rewritten = processor.rewrite(product(img(FIRST_HTML) + img(SECOND), img(SECOND)), Map.of(sha(FIRST), KEY, sha(SECOND), OTHER_KEY));

        assertThat(rewritten.html()).contains(MANAGED, SECOND);
        assertThat(rewritten.htmlEn()).isEqualTo(img(SECOND));
        assertThat(rewritten.replacedReferences()).isOne();
        assertThat(rewritten.replacedImages()).isOne();
        assertThat(rewritten.unconfirmedReferences()).isEqualTo(2);
        assertThat(rewritten.unresolvedReferences()).isEqualTo(2);
        verify(storage).confirm(OTHER_KEY);
    }

    @Test
    @DisplayName("한 키라도 판정할 수 없으면 앞서 확인한 이미지까지 전체를 거절한다 — 메시지에 주소 · 키가 없다")
    void rejectsEverythingWhenStorageIsUndetermined() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        given(storage.confirm(OTHER_KEY)).willThrow(new ProductDetailImageException(ProductDetailImageErrorCode.STORAGE_UNDETERMINED));

        rejected(() -> processor.rewrite(product(img(FIRST_HTML), img(SECOND)), Map.of(sha(FIRST), KEY, sha(SECOND), OTHER_KEY)),
            ProductDetailImageErrorCode.STORAGE_UNDETERMINED);
    }

    @ParameterizedTest
    @ValueSource(classes = {IllegalArgumentException.class, IllegalStateException.class, NullPointerException.class})
    @DisplayName("포트가 알린 판정 불가가 아닌 실패는 코드 결함이다 — 503 이나 003 으로 바꾸지 않고 그대로 나간다")
    void doesNotHideDefects(Class<? extends RuntimeException> defect) {
        given(storage.confirm(KEY)).willThrow(defect);

        assertThatThrownBy(() -> processor.rewrite(product(img(FIRST_HTML), null), Map.of(sha(FIRST), KEY))).isExactlyInstanceOf(defect);
    }

    @Test
    @DisplayName("확인 예산은 키마다 시작 전에 본다 — 예산 안에서 시작한 확인은 끝까지 쓰고, 다음 키는 시작하지 않는다")
    void checksBudgetBeforeEachKey(CapturedOutput output) {
        given(storage.confirm(KEY)).willAnswer(invocation -> {
            nanos.addAndGet(BUDGET.toNanos());
            return Optional.of(MANAGED);
        });
        var approvals = Map.of(sha(FIRST), KEY, sha(SECOND), OTHER_KEY);

        assertThat(processor.rewrite(product(img(FIRST_HTML) + img(FIRST_HTML), null), approvals).replacedReferences()).isEqualTo(2);
        rejected(() -> processor.rewrite(product(img(FIRST_HTML) + img(SECOND), null), approvals), ProductDetailImageErrorCode.STORAGE_UNDETERMINED);
        verify(storage, never()).confirm(OTHER_KEY);
        assertThat(output.getAll()).containsOnlyOnce("code=PRODUCT_DETAIL_IMAGE_002, reason=CONFIRM_BUDGET_EXCEEDED").doesNotContain("images.example.com", KEY, OTHER_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"//images.example.com/x.jpg", "http://images.example.com/x.jpg", MEDIA + "/products/media/1/plain.jpg"})
    @DisplayName("출처 조회가 내지 않는 주소는 승인이 있어도 확인하거나 바꾸지 않는다")
    void ignoresApprovalForSourceNeverOffered(String source) {
        Rewritten rewritten = processor.rewrite(product(img(source), null), Map.of(sha(source), KEY));

        assertThat(rewritten.replacedReferences()).isZero();
        assertThat(rewritten.html()).isEqualTo(img(source));
        verifyNoInteractions(storage);
    }

    @Test
    @DisplayName("저장소 공개 주소가 상품 미디어 기준 주소에서 같은 키로 역산되지 않으면 거절한다")
    void rejectsAddressThatDoesNotMapBackToKey(CapturedOutput output) {
        given(storage.confirm(anyString())).willReturn(Optional.of("https://other.example.test/" + KEY));

        rejected(() -> processor.rewrite(product(img(FIRST_HTML), null), Map.of(sha(FIRST), KEY)), ProductDetailImageErrorCode.REPLACEMENT_REJECTED);
        assertThat(output.getAll()).contains("code=PRODUCT_DETAIL_IMAGE_003, reason=REWRITER_REJECTED").doesNotContain("example", KEY);
    }

    @Test
    @DisplayName("바꾼 본문이 20만 자를 넘으면 거절하고, 정확히 20만 자면 받는다")
    void rejectsBodyOverLimit() {
        given(storage.confirm(KEY)).willReturn(Optional.of(MANAGED));
        var approvals = Map.of(sha(SECOND), KEY);
        int overhead = processor.rewrite(product(img(SECOND) + "<p></p>", null), approvals).html().length();
        String exact = img(SECOND) + "<p>" + "a".repeat(200_000 - overhead) + "</p>";

        assertThat(processor.rewrite(product(exact, null), approvals).html()).hasSize(200_000);
        rejected(() -> processor.rewrite(product(exact.replace("</p>", "a</p>"), null), approvals), ProductDetailImageErrorCode.DESCRIPTION_TOO_LONG);
    }

    @Test
    @DisplayName("꺼져 있거나 미디어 기준 주소가 없으면 시작하지 않는다")
    void requiresFlagAndMediaBase(CapturedOutput output) {
        processor.requireAvailable();
        rejected(() -> processor(null, MEDIA).requireAvailable(), ProductDetailImageErrorCode.MIGRATION_DISABLED);
        rejected(() -> processor(false, "").requireAvailable(), ProductDetailImageErrorCode.MIGRATION_DISABLED);
        rejected(() -> processor(true, "").requireAvailable(), ProductDetailImageErrorCode.STORAGE_UNDETERMINED);
        assertThat(output.getAll()).containsOnlyOnce("code=PRODUCT_DETAIL_IMAGE_002, reason=MEDIA_BASE_URL_MISSING");
        assertThatThrownBy(() -> new ProductDetailImageMigrationProperties(false, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }

    private ProductDetailImageBodyRewriteProcessor processor(Boolean enabled, String mediaBase) {
        MediaUrlPolicy policy = MediaUrlPolicy.of(mediaBase);
        return new ProductDetailImageBodyRewriteProcessor(storage, new ProductDetailImageReferenceRewriter(policy), new ProductDescriptionSanitizer(), policy,
            new ProductDetailImageMigrationProperties(enabled, BUDGET), nanos::get);
    }

    private static Product product(String html, String htmlEn) {
        Product product = mock(Product.class);
        given(product.id()).willReturn(7301L);
        given(product.version()).willReturn(3L);
        given(product.descriptionHtml()).willReturn(html);
        given(product.descriptionHtmlEn()).willReturn(htmlEn);
        return product;
    }

    private static void rejected(Runnable action, ProductDetailImageErrorCode code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ProductDetailImageException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(code);
            for (Throwable current = failure; current != null; current = current.getCause()) {
                assertThat(current.toString()).doesNotContain("example", KEY, OTHER_KEY);
            }
        });
    }

    private static String sha(String source) {
        return ProductDetailImageBodyRewriteProcessor.sourceSha256(source);
    }

    private static String img(String src) {
        return "<img src='" + src + "'>";
    }
}
