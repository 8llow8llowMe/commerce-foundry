package com.commercefoundry.apigateway.route;

import java.util.List;
import java.util.stream.Stream;
import lombok.Getter;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 게이트웨이 라우트의 정본. {@code api-design-guide.md} §1-2 "서비스별 경로 소유" 표를 그대로 옮긴다 (고객 → 어드민 순).
 *
 * <p>새 경로 접두어를 만들면 그 표와 이 enum 을 함께 고친다. yml 에 라우트를 따로 적지 않는다 — 정본이 둘이 된다.
 * {@code /internal/**} 은 어떤 상수에도 넣지 않는다. 서비스 간 API 는 외부에서 닿지 않아야 한다 ({@code architecture-guide.md} §6).
 */
@Getter
public enum ServiceRoute {

    AUTH("auth-service",
        "/api/v1/auth/**", "/api/v1/members/**",
        "/api/v1/admin/members/**", "/api/v1/admin/audit-logs/**",
        "/api/v1/admin/admins/**", "/api/v1/admin/me/**"),
    PRODUCT("product-service",
        "/api/v1/categories/**", "/api/v1/products/**", "/api/v1/displays/**", "/api/v1/looks/**",
        "/api/v1/admin/categories/**", "/api/v1/admin/products/**", "/api/v1/admin/stocks/**", "/api/v1/admin/displays/**",
        "/api/v1/admin/size-chart-templates/**", "/api/v1/admin/size-chart-drafts/**",
        "/api/v1/admin/looks/**", "/api/v1/admin/skus/**", "/api/v1/admin/product-drafts/**"),
    ORDER("order-service",
        "/api/v1/carts/**", "/api/v1/orders/**",
        "/api/v1/admin/orders/**", "/api/v1/admin/claims/**"),
    PAYMENT("payment-service",
        "/api/v1/payments/**",
        "/api/v1/admin/payments/**", "/api/v1/admin/settlements/**"),
    DELIVERY("delivery-service",
        "/api/v1/deliveries/**", "/api/v1/shipping-fees/**",
        "/api/v1/admin/deliveries/**", "/api/v1/admin/shipping-policies/**"),
    OPERATIONS("operations-service",
        "/api/v1/store/**", "/api/v1/analytics/events", "/api/v1/admin/store/**", "/api/v1/admin/analytics/**",
        "/api/v1/admin/jobs/**", "/api/v1/admin/notifications/**", "/api/v1/admin/onboarding/**", "/api/v1/admin/campaigns/**",
        "/api/v1/admin/settlement-reconcile-jobs/**", "/api/v1/admin/reports/**"),
    // /ws/v1/support/** — 고객 상담 실시간 연결(원시 WebSocket, 1회용 티켓 인증 #470 PR-1a). SCG 가 Upgrade 요청을 ws 로 프록시한다.
    // 게이트웨이 보안 체인은 어드민 경로만 토큰을 요구하므로 이 경로는 그대로 지나가고, 티켓 검증은 support 가 한다
    SUPPORT("support-service",
        "/api/v1/support/**", "/ws/v1/support/**",
        "/api/v1/admin/support/**");

    /** Eureka 에 등록되는 {@code spring.application.name}. 라우트 id 로도 쓴다. */
    private final String serviceId;

    /** 이 서비스가 소유하는 경로 패턴 (Spring {@code PathPattern} 문법). */
    private final List<String> pathPatterns;

    // 운영 비서(#224)는 접두어 전체를 열지 않는다 — 질문 컬렉션 POST(접수) · 단건 GET(조회), 매출 문장 문의 컬렉션 POST · 단건 GET,
    // 탐지 결과 목록 GET(P3-1), 탐지 결과 설명 컬렉션 POST · 단건 GET 만 operations-service 로 보낸다
    private static final PathPattern ASSISTANT_QUESTIONS =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/questions");
    private static final PathPattern ASSISTANT_QUESTION =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/questions/{questionId}");
    private static final PathPattern ASSISTANT_SALES_INQUIRIES =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/sales-inquiries");
    private static final PathPattern ASSISTANT_SALES_INQUIRY =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/sales-inquiries/{inquiryId}");
    private static final PathPattern ASSISTANT_FINDINGS =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/findings");
    private static final PathPattern ASSISTANT_FINDING_EXPLANATIONS =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/finding-explanations");
    private static final PathPattern ASSISTANT_FINDING_EXPLANATION =
        PathPatternParser.defaultInstance.parse("/api/v1/admin/assistant/finding-explanations/{explanationId}");

    /** 일반 경로와 메서드가 지정된 경로를 포함한 서비스별 소유 표의 패턴. */
    public List<String> getOwnedPathPatterns() {
        return switch (this) {
            case PRODUCT -> Stream.concat(pathPatterns.stream(),
                Stream.concat(PublicPageRoutes.pathPatterns().stream(), AdminPageDraftRoutes.pathPatterns().stream())).toList();
            case OPERATIONS -> Stream.concat(pathPatterns.stream(),
                Stream.of(ASSISTANT_QUESTIONS.getPatternString(), ASSISTANT_QUESTION.getPatternString(), ASSISTANT_SALES_INQUIRIES.getPatternString(),
                    ASSISTANT_SALES_INQUIRY.getPatternString(), ASSISTANT_FINDINGS.getPatternString(), ASSISTANT_FINDING_EXPLANATIONS.getPatternString(),
                    ASSISTANT_FINDING_EXPLANATION.getPatternString())).toList();
            default -> pathPatterns;
        };
    }

    /**
     * 운영 비서의 메서드 지정 경로 — 질문 {@code POST /api/v1/admin/assistant/questions} · {@code GET .../{questionId}},
     * 매출 문장 문의 {@code POST /api/v1/admin/assistant/sales-inquiries} · {@code GET .../{inquiryId}},
     * 탐지 결과 목록 {@code GET /api/v1/admin/assistant/findings}(정확 경로, 질의 문자열은 경로 판정 밖) 와
     * 탐지 결과 설명 {@code POST /api/v1/admin/assistant/finding-explanations} · {@code GET .../{explanationId}} 만.
     */
    public static boolean matchesAssistant(HttpMethod method, PathContainer path) {
        return (HttpMethod.POST.equals(method)
                && (ASSISTANT_QUESTIONS.matches(path) || ASSISTANT_SALES_INQUIRIES.matches(path) || ASSISTANT_FINDING_EXPLANATIONS.matches(path)))
            || (HttpMethod.GET.equals(method)
                && (ASSISTANT_QUESTION.matches(path) || ASSISTANT_SALES_INQUIRY.matches(path) || ASSISTANT_FINDINGS.matches(path)
                    || ASSISTANT_FINDING_EXPLANATION.matches(path)));
    }

    ServiceRoute(String serviceId, String... pathPatterns) {
        this.serviceId = serviceId;
        this.pathPatterns = List.of(pathPatterns);
    }
}
