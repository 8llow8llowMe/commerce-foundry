package com.commercefoundry.apigateway.route;

import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

public final class PublicPageRoutes {
    static final String PAGE = "/api/v1/pages/{slug}";

    private static final PathPattern PAGE_PATTERN = PathPatternParser.defaultInstance.parse(PAGE);

    private PublicPageRoutes() {
    }

    public static boolean matches(HttpMethod method, PathContainer path) {
        return HttpMethod.GET.equals(method) && PAGE_PATTERN.matches(path);
    }
}
