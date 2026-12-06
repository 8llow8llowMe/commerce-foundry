package com.commercefoundry.apigateway.route;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** 상품 서비스의 어드민 초안 경로와 허용 메서드. 라우팅과 쓰기 제한이 같은 경계를 쓴다. */
public final class AdminPageDraftRoutes {

    private static final Map<PathPattern, Set<HttpMethod>> METHODS_BY_PATH = Map.of(
        PathPatternParser.defaultInstance.parse("/api/v1/admin/pages"), Set.of(HttpMethod.POST),
        PathPatternParser.defaultInstance.parse("/api/v1/admin/pages/{pageId}"), Set.of(HttpMethod.GET, HttpMethod.PUT)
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

    public static boolean matchesWrite(HttpMethod method, PathContainer path) {
        return !HttpMethod.GET.equals(method) && matches(method, path);
    }
}
