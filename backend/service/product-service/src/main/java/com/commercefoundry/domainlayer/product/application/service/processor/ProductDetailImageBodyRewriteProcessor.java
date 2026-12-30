package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageErrorCode;
import com.commercefoundry.domainlayer.product.application.exception.ProductDetailImageException;
import com.commercefoundry.domainlayer.product.application.info.ProductDetailImageSourcesInfo;
import com.commercefoundry.domainlayer.product.application.port.out.ProductDetailImageStoragePort;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.ApprovedImage;
import com.commercefoundry.domainlayer.product.application.service.processor.ProductDetailImageReferenceRewriter.Result;
import com.commercefoundry.domainlayer.product.domain.model.Product;
import com.commercefoundry.global.media.MediaUrlPolicy;
import com.commercefoundry.global.properties.ProductDetailImageMigrationProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 등록된 상품의 국문 · 영문 본문에서 외부 이미지를 모으고, 승인된 원본을 관리 이미지로 바꾼다 (#678). DB 를 쓰지 않으며 스토리지를 읽으므로 트랜잭션 밖에서 부른다.
 *
 * <p><b>미해결 참조({@code unresolvedReferences})</b> — 출처 조회와 교체 결과가 같은 규칙으로 센다. 빈 값이 아닌 {@code img[src]} 가운데 우리 미디어 기준 주소로 키가
 * 역산되는 공개 이미지({@link MediaUrlPolicy#keyOf} — 이관된 D5 이미지 포함)를 뺀 참조 수다. 고유 주소 수가 아니다. https 가 아닌 주소({@code //} ·
 * {@code http://} · {@code data:} · 상대 주소)는 출처로 내지 않고 바꾸지도 않지만 미해결로 센다. 교체 결과는 저장할 본문(정제한 뒤)에서 센다.
 */
@Slf4j
@Component
public class ProductDetailImageBodyRewriteProcessor {

    static final int MAX_SOURCES = 100;
    static final int MAX_SOURCE_LENGTH = 2_048;
    /** 어드민 상품 수정({@code ProductHeaderUpdateRequest})과 같은 상한. */
    static final int MAX_DESCRIPTION_LENGTH = 200_000;
    private static final String HTTPS = "https://";

    private final ProductDetailImageStoragePort productDetailImageStoragePort;
    private final ProductDetailImageReferenceRewriter productDetailImageReferenceRewriter;
    private final ProductDescriptionSanitizer productDescriptionSanitizer;
    private final MediaUrlPolicy mediaUrlPolicy;
    private final ProductDetailImageMigrationProperties properties;
    private final LongSupplier nanoClock;

    @Autowired
    public ProductDetailImageBodyRewriteProcessor(ProductDetailImageStoragePort productDetailImageStoragePort,
        ProductDetailImageReferenceRewriter productDetailImageReferenceRewriter, ProductDescriptionSanitizer productDescriptionSanitizer,
        MediaUrlPolicy mediaUrlPolicy, ProductDetailImageMigrationProperties properties) {
        this(productDetailImageStoragePort, productDetailImageReferenceRewriter, productDescriptionSanitizer, mediaUrlPolicy, properties, System::nanoTime);
    }

    ProductDetailImageBodyRewriteProcessor(ProductDetailImageStoragePort productDetailImageStoragePort,
        ProductDetailImageReferenceRewriter productDetailImageReferenceRewriter, ProductDescriptionSanitizer productDescriptionSanitizer,
        MediaUrlPolicy mediaUrlPolicy, ProductDetailImageMigrationProperties properties, LongSupplier nanoClock) {
        this.productDetailImageStoragePort = productDetailImageStoragePort;
        this.productDetailImageReferenceRewriter = productDetailImageReferenceRewriter;
        this.productDescriptionSanitizer = productDescriptionSanitizer;
        this.mediaUrlPolicy = mediaUrlPolicy;
        this.properties = properties;
        this.nanoClock = nanoClock;
    }

    /** DB · 스토리지를 읽기 전에 부른다. 미디어 기준 주소가 없으면 우리 이미지와 외부 이미지를 구분하지 못한다. */
    public void requireAvailable() {
        if (!properties.enabled()) {
            throw new ProductDetailImageException(ProductDetailImageErrorCode.MIGRATION_DISABLED);
        }
        if (!mediaUrlPolicy.isConfigured()) {
            throw refused(ProductDetailImageErrorCode.STORAGE_UNDETERMINED, "MEDIA_BASE_URL_MISSING");
        }
    }

    /** 이관할 https 원본을 본문에 처음 나온 순서로 한 번씩 낸다. 상한을 넘거나 너무 긴 주소는 빼고 {@code truncated} 로 알린다. */
    public ProductDetailImageSourcesInfo collectSources(Product product) {
        List<String> references = unresolvedSources(product.descriptionHtml());
        references.addAll(unresolvedSources(product.descriptionHtmlEn()));
        Map<String, String> sources = new LinkedHashMap<>();
        boolean truncated = false;
        for (String source : references) {
            if (!isHttps(source)) {
                continue;
            }
            if (source.length() > MAX_SOURCE_LENGTH) {
                truncated = true;
                continue;
            }
            String sourceSha256 = sourceSha256(source);
            if (sources.size() < MAX_SOURCES) {
                sources.putIfAbsent(sourceSha256, source);
            } else if (!sources.containsKey(sourceSha256)) {
                truncated = true;
            }
        }
        return new ProductDetailImageSourcesInfo(product.id(), product.version(),
            sources.entrySet().stream().map(entry -> new ProductDetailImageSourcesInfo.Source(entry.getKey(), entry.getValue())).toList(),
            references.size(), truncated);
    }

    /**
     * 본문에 실제로 나온 승인만 확인해 바꾼다. 확인된 부재 · 불일치는 그 참조만 원문으로 두고, 판정할 수 없으면 일부도 바꾸지 않고 전체를 거절한다.
     * 정제는 참조를 바꾼 본문에만 한다 — 바꾸지 않은 본문은 원문 그대로다. 정제가 남은 원본 이미지를 지우거나 주소를 바꾸면 저장하지 않도록 거절한다.
     *
     * @param approvals 원본 주소의 SHA-256({@link #sourceSha256}) → 관리 키
     */
    public Rewritten rewrite(Product product, Map<String, String> approvals) {
        ApprovedImages images = new ApprovedImages(approvals);
        Body html = rewriteBody(product.descriptionHtml(), images);
        Body htmlEn = rewriteBody(product.descriptionHtmlEn(), images);
        return new Rewritten(html.html(), htmlEn.html(), html.replacedReferences() + htmlEn.replacedReferences(),
            images.replacedSources.size(), html.unresolvedReferences() + htmlEn.unresolvedReferences(), images.unconfirmedReferences,
            html.sanitized() || htmlEn.sanitized());
    }

    /** 승인이 가리키는 원본의 이름표. 출처 조회와 교체가 이 함수 하나를 쓴다. {@code source} 는 치환기가 넘기는, 앞뒤 공백을 지운 속성 값이다. */
    static String sourceSha256(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", failure);
        }
    }

    private Body rewriteBody(String html, ApprovedImages images) {
        List<String> before = unresolvedSources(html);
        // 스토리지 확인은 치환기 밖에서 끝낸다 — 치환기의 거절(IllegalArgumentException)과 포트의 코드 결함이 섞이지 않는다.
        before.forEach(images::confirm);
        Result result;
        try {
            result = productDetailImageReferenceRewriter.rewriteUsing(html, images::find);
        } catch (IllegalArgumentException failure) {
            throw refused(ProductDetailImageErrorCode.REPLACEMENT_REJECTED, "REWRITER_REJECTED");
        }
        if (result.replacedReferences() == 0) {
            return new Body(html, 0, before.size(), false);
        }
        ProductDescriptionSanitizer.Result sanitized = productDescriptionSanitizer.sanitize(result.html());
        List<String> remaining = unresolvedSources(result.html());
        if (!remaining.equals(unresolvedSources(sanitized.html()))) {
            throw refused(ProductDetailImageErrorCode.REPLACEMENT_REJECTED, "SANITIZER_CHANGED_REMAINING_SOURCES");
        }
        if (sanitized.html().length() > MAX_DESCRIPTION_LENGTH) {
            throw new ProductDetailImageException(ProductDetailImageErrorCode.DESCRIPTION_TOO_LONG);
        }
        return new Body(sanitized.html(), result.replacedReferences(), remaining.size(), sanitized.changed());
    }

    /** 미해결 참조의 주소(앞뒤 공백을 지운 값). 본문 순서 그대로이고 중복도 남긴다. */
    private List<String> unresolvedSources(String html) {
        List<String> sources = new ArrayList<>();
        productDetailImageReferenceRewriter.rewriteUsing(html, source -> {
            if (!isOurPublicImage(source)) {
                sources.add(source);
            }
            return null;
        });
        return sources;
    }

    /** 로그에는 고정된 이유만 남긴다 — 주소 · 키 · 본문 · 원인 메시지를 싣지 않는다. */
    private static ProductDetailImageException refused(ProductDetailImageErrorCode code, String reason) {
        log.warn("product detail image migration refused. code={}, reason={}", code.getCode(), reason);
        return new ProductDetailImageException(code);
    }

    private boolean isOurPublicImage(String source) {
        return mediaUrlPolicy.keyOf(source).isPresent();
    }

    private static boolean isHttps(String source) {
        return source.regionMatches(true, 0, HTTPS, 0, HTTPS.length());
    }

    /**
     * @param html 저장할 국문 본문. 바꾼 참조가 없으면 원문이다
     * @param htmlEn 저장할 영문 본문. 바꾼 참조가 없으면 원문이다
     * @param replacedImages 참조가 하나 이상 바뀐 원본 주소의 수. 국문 · 영문을 합쳐 한 번만 센다
     */
    public record Rewritten(
        String html, String htmlEn, int replacedReferences, int replacedImages, int unresolvedReferences, int unconfirmedReferences, boolean sanitized
    ) {

        @Override
        public String toString() {
            return "Rewritten[replacedReferences=" + replacedReferences + ", replacedImages=" + replacedImages
                + ", unresolvedReferences=" + unresolvedReferences + ", unconfirmedReferences=" + unconfirmedReferences + ", sanitized=" + sanitized + "]";
        }
    }

    private record Body(String html, int replacedReferences, int unresolvedReferences, boolean sanitized) {

        @Override
        public String toString() {
            return "Body[redacted]";
        }
    }

    /** 요청 하나의 승인 조회. 같은 키는 한 번만 확인하고, 출처 조회가 내지 않는 주소는 승인이 있어도 바꾸지 않는다. */
    private final class ApprovedImages {

        private final Map<String, String> approvals;
        private final Map<String, Optional<ApprovedImage>> confirmed = new HashMap<>();
        private final Set<String> replacedSources = new HashSet<>();
        private final long startedAt = nanoClock.getAsLong();
        private int unconfirmedReferences;

        private ApprovedImages(Map<String, String> approvals) {
            this.approvals = approvals;
        }

        private void confirm(String source) {
            String storageKey = approvedKeyOf(source);
            if (storageKey == null || confirmed.containsKey(storageKey)) {
                return;
            }
            if (nanoClock.getAsLong() - startedAt >= properties.confirmBudget().toNanos()) {
                throw refused(ProductDetailImageErrorCode.STORAGE_UNDETERMINED, "CONFIRM_BUDGET_EXCEEDED");
            }
            confirmed.put(storageKey, productDetailImageStoragePort.confirm(storageKey).map(publicUrl -> new ApprovedImage(storageKey, publicUrl)));
        }

        /** {@link #confirm} 이 끝난 결과만 읽는다. 돌려준 이미지는 치환기가 반드시 바꾸거나 요청 전체를 거절하므로 여기서 바뀐 원본을 센다. */
        private ApprovedImage find(String source) {
            String storageKey = approvedKeyOf(source);
            if (storageKey == null) {
                return null;
            }
            Optional<ApprovedImage> image = confirmed.get(storageKey);
            if (image.isEmpty()) {
                unconfirmedReferences++;
                return null;
            }
            replacedSources.add(sourceSha256(source));
            return image.get();
        }

        private String approvedKeyOf(String source) {
            return isOurPublicImage(source) || !isHttps(source) || source.length() > MAX_SOURCE_LENGTH ? null : approvals.get(sourceSha256(source));
        }
    }
}
