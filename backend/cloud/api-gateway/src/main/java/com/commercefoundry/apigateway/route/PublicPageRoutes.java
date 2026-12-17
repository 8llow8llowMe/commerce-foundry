package com.commercefoundry.apigateway.route;

import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 고객 게시 문서와 그 문서가 참조하는 게시 이미지(#75)의 정확 경로. 둘 다 GET 만 product-service 로 보낸다.
 * {@code /api/v1/pages/**} 같은 와일드카드로 넓히지 않는다 — 익명 GET 은 세지 않으므로 열린 경로가 곧 노출면이다.
 */
public final class PublicPageRoutes {
    static final String PAGE = "/api/v1/pages/{slug}";
    static final String PAGE_ASSET = "/api/v1/pages/{slug}/assets/{assetId}";

    private static final PathPattern PAGE_PATTERN = PathPatternParser.defaultInstance.parse(PAGE);
    private static final PathPattern PAGE_ASSET_PATTERN = PathPatternParser.defaultInstance.parse(PAGE_ASSET);

    private PublicPageRoutes() {
    }

    static List<String> pathPatterns() {
        return List.of(PAGE, PAGE_ASSET);
    }

    public static boolean matches(HttpMethod method, PathContainer path) {
        return HttpMethod.GET.equals(method) && (PAGE_PATTERN.matches(path) || PAGE_ASSET_PATTERN.matches(path));
    }
}
