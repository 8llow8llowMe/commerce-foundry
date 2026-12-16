package com.commercefoundry.apigateway.route;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 상품 서비스의 어드민 초안·버전 이력·게시·복원·이미지 업로드·이미지 미리보기 경로와 허용 메서드. 라우팅과 쓰기 제한이 같은 경계를 쓴다.
 *
 * <p>이미지 업로드 발급·확정(#75)은 초안 쓰기와 다른 버킷으로 센다 — {@link #matchesImageUpload}. 미리보기 GET 은 세지 않는다.
 */
public final class AdminPageDraftRoutes {

    private static final PathPattern IMAGE_UPLOADS = PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/image-uploads");
    private static final PathPattern IMAGE_UPLOAD_CONFIRMATION =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/image-uploads/{uploadKey}/confirm");
    private static final PathPattern ASSET = PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/assets/{assetId}");

    /** 경로를 더할 때도 고정 세그먼트 패턴만 쓴다. {@code /api/v1/admin/pages/**} 같은 와일드카드로 넓히지 않는다. */
    private static final Map<PathPattern, Set<HttpMethod>> METHODS_BY_PATH = Map.ofEntries(
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages"), Set.of(HttpMethod.POST)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}"), Set.of(HttpMethod.GET, HttpMethod.PUT)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/versions"), Set.of(HttpMethod.GET)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/versions/{version}"), Set.of(HttpMethod.GET)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/publication"), Set.of(HttpMethod.POST)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/publications"), Set.of(HttpMethod.GET)),
        Map.entry(PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}/publications/{version}/restoration"), Set.of(HttpMethod.POST)),
        Map.entry(IMAGE_UPLOADS, Set.of(HttpMethod.POST)),
        Map.entry(IMAGE_UPLOAD_CONFIRMATION, Set.of(HttpMethod.POST)),
        Map.entry(ASSET, Set.of(HttpMethod.GET))
    );

    private AdminPageDraftRoutes() {
    }

    static List<String> pathPatterns() {
        return METHODS_BY_PATH.keySet().stream().map(PathPattern::getPatternString).toList();
    }

    public static boolean matches(HttpMethod method, PathContainer path) {
        return METHODS_BY_PATH.entrySet().stream()
            .anyMatch(entry -> entry.getValue().contains(method) && entry.getKey().matches(path));
    }

    /** 열린 쓰기 전부. 이미지 업로드 발급·확정도 맞으므로 정책은 {@link #matchesImageUpload} 를 먼저 본다. */
    public static boolean matchesWrite(HttpMethod method, PathContainer path) {
        return !HttpMethod.GET.equals(method) && matches(method, path);
    }

    /** 이미지 업로드 발급({@code POST .../image-uploads})과 확정({@code POST .../image-uploads/{uploadKey}/confirm})만. */
    public static boolean matchesImageUpload(HttpMethod method, PathContainer path) {
        return HttpMethod.POST.equals(method) && (IMAGE_UPLOADS.matches(path) || IMAGE_UPLOAD_CONFIRMATION.matches(path));
    }
}
