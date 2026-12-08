package com.commercefoundry.domainlayer.product.application.service.processor;

import com.commercefoundry.global.media.MediaUrlPolicy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Range;
import org.jsoup.parser.Parser;
import org.springframework.stereotype.Component;

/** 상품별 적재 성공 매핑으로 D5 상세 이미지 참조를 치환한다. 상품 쓰기 경계에서 별도로 HTML을 정제한다. */
@Component
@RequiredArgsConstructor
public class ProductDetailImageReferenceRewriter {

    private static final Pattern MIGRATED_KEY = Pattern.compile("products/migrated/[0-9a-f]{64}\\.(?:jpg|png|webp)");

    private final MediaUrlPolicy mediaUrlPolicy;

    public Result rewrite(String html, Map<String, ApprovedImage> approvedImages) {
        return rewriteUsing(html, source -> approvedImages.get(source));
    }

    Result rewriteUsing(String html, Function<String, ApprovedImage> approvedImageFor) {
        if (html == null || html.isBlank()) {
            return new Result(html, 0, 0);
        }
        var document = Jsoup.parse(html, "", Parser.htmlParser().setTrackPosition(true));
        List<Replacement> replacements = new ArrayList<>();
        int unresolvedReferences = 0;
        for (var image : document.select("img[src]")) {
            String source = image.attr("src").strip();
            if (source.isEmpty() || mediaUrlPolicy.keyOf(source).filter(key -> MIGRATED_KEY.matcher(key).matches()).isPresent()) {
                continue;
            }
            ApprovedImage approved = approvedImageFor.apply(source);
            if (approved == null) {
                unresolvedReferences++;
                continue;
            }
            String publicUrl = requireManagedUrl(approved);
            Range range = image.attributes().sourceRange("src").valueRange();
            replacements.add(replacement(html, source, range, publicUrl));
        }
        if (replacements.isEmpty()) {
            return new Result(html, 0, unresolvedReferences);
        }

        // 뒤쪽부터 원문을 수정해 다른 속성이나 HTML 직렬화 형태를 보존한다.
        replacements.sort(Comparator.comparingInt(Replacement::start).reversed());
        StringBuilder output = new StringBuilder(html);
        for (Replacement replacement : replacements) {
            output.replace(replacement.start(), replacement.end(), replacement.value());
        }
        return new Result(output.toString(), replacements.size(), unresolvedReferences);
    }

    private String requireManagedUrl(ApprovedImage approved) {
        String key = approved.storageKey();
        if (key == null || !MIGRATED_KEY.matcher(key).matches()
            || mediaUrlPolicy.keyOf(approved.publicUrl()).filter(key::equals).isEmpty()) {
            throw new IllegalArgumentException("이관 이미지의 관리 키와 공개 주소가 일치하지 않습니다.");
        }
        return approved.publicUrl();
    }

    private static Replacement replacement(String html, String source, Range range, String publicUrl) {
        int start = range.startPos();
        int end = range.endPos();
        if (!range.isTracked() || start <= 0 || end < start || end > html.length()
            || !Parser.unescapeEntities(html.substring(start, end), true).strip().equals(source)) {
            throw new IllegalArgumentException("이관 이미지 주소의 원문 위치를 확인할 수 없습니다.");
        }
        String escaped = publicUrl.replace("&", "&amp;").replace("\"", "&quot;").replace("'", "&#39;");
        char opening = html.charAt(start - 1);
        String value = opening == '\'' || opening == '"' ? escaped : "\"" + escaped + "\"";
        return new Replacement(start, end, value);
    }

    /** 원본 하나를 검증·적재한 호출자가 제공하는 상품별 승인 값이다. */
    public record ApprovedImage(String storageKey, String publicUrl) {

        @Override
        public String toString() {
            return "ApprovedImage[]";
        }
    }

    /** 개수는 고유 URL이 아닌 본문의 참조 수다. */
    public record Result(String html, int replacedReferences, int unresolvedReferences) {

        @Override
        public String toString() {
            return "Result[replacedReferences=" + replacedReferences + ", unresolvedReferences=" + unresolvedReferences + "]";
        }
    }

    private record Replacement(int start, int end, String value) {
    }
}
