package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * operations-service 어드민 핸들러 → 기능 권한 표 (#588, {@code security-guide.md} §3-1). 실제 MVC 매핑의 {@code /api/v1/admin/**} 핸들러를 모두 모아
 * (HTTP 메서드, 경로) → {@code @PreAuthorize} 식을 아래 표와 양방향으로 대조한다 — 표에 없는 새 핸들러, 사라진 핸들러, 식이 바뀐 핸들러가 모두 실패다.
 * 새 어드민 핸들러를 더하면 이 표에 권한을 정해 적는다. 조회는 {@code *_READ}, 변경은 {@code *_MANAGE} 이고 {@code MANAGE} 가 {@code READ} 를 포함하지 않는다.
 *
 * <p>애노테이션은 {@code OperationsServiceApplicationTests} 와 같아 컨텍스트를 같이 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OperationsAdminAuthorizationMappingTest {

    private static final String ADMIN_PREFIX = "/api/v1/admin";

    /**
     * <ul>
     *   <li>캠페인 수신 대상 미리보기 = CS_READ — 회원 목록과 같은 노출 수준이고 저장 · 발송하지 않는다.</li>
     *   <li>캠페인 관리 — 조회 CS_READ, 등록 · 수정 CS_MANAGE. 활성화 · 일시중지 · 종료는 대표만(SETTINGS_MANAGE) — 고객에게 나갈 내용을 확정하는 결정이다.</li>
     *   <li>백그라운드 작업 = REPORT. 지금 등록되는 작업 종류는 리포트 · 집계다. 정산 · 원가 · 개인정보를 담는 작업 종류가 생기면 종류별로 따로 정한다.</li>
     *   <li>법적 문서 · 상점 프로필 · 푸터 · 상단 메뉴 = SETTINGS — 공개 설정 변경은 대표만(SETTINGS_MANAGE).</li>
     *   <li>알림 · 온보딩 = OPERATOR — 본인 수신함 · 본인 진행만 다룬다(유스케이스가 토큰의 memberId 로 거른다).</li>
     *   <li>운영 비서 탐지 결과 목록 = OPERATOR ∧ (FULFILLMENT_READ ∨ ORDER_READ) — 종류별 조회 권한(출고 지연 FULFILLMENT_READ · 미처리 반품 ORDER_READ)
     *       중 하나라도 있어야 URL 을 통과하고, 유스케이스가 토큰 역할의 종류별 조회 권한으로 보이는 종류를 다시 거른다(#224 P3-1, 작업 목록과 같은 모양).
     *       괄호 안 or 라 운영자 역할이 필요조건이다(정적 식 규칙 R2). 종류를 더해 새 권한을 쓰면 or 에 더한다.</li>
     *   <li>정산 재대사 등록 = SETTLEMENT_MANAGE — payment 의 정산 어드민(불일치 해소 등)과 같은 기능 권한이다. 진행 · 결과는 작업 API 가 작업 종류의
     *       조회 권한(SETTLEMENT_READ)으로 거른다.</li>
     * </ul>
     */
    private static final Map<String, String> EXPECTED = Map.ofEntries(
        // 캠페인
        Map.entry("POST /api/v1/admin/campaigns/recipient-previews", AdminAuthority.CS_READ),
        Map.entry("GET /api/v1/admin/campaigns", AdminAuthority.CS_READ),
        Map.entry("GET /api/v1/admin/campaigns/{campaignId}", AdminAuthority.CS_READ),
        Map.entry("GET /api/v1/admin/campaigns/{campaignId}/deliveries", AdminAuthority.CS_READ),
        Map.entry("POST /api/v1/admin/campaigns", AdminAuthority.CS_MANAGE),
        Map.entry("PUT /api/v1/admin/campaigns/{campaignId}", AdminAuthority.CS_MANAGE),
        Map.entry("POST /api/v1/admin/campaigns/{campaignId}/activation", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/campaigns/{campaignId}/suspension", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/campaigns/{campaignId}/termination", AdminAuthority.SETTINGS_MANAGE),
        // 정산 재대사 등록
        Map.entry("POST /api/v1/admin/settlement-reconcile-jobs", AdminAuthority.SETTLEMENT_MANAGE),
        // 방문 분석 — ADMIN과 OWNER 전용
        Map.entry("GET /api/v1/admin/analytics/products/top", AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')"),
        Map.entry("GET /api/v1/admin/analytics/products/{productId}/daily", AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')"),
        Map.entry("GET /api/v1/admin/analytics/summary", AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')"),
        Map.entry("GET /api/v1/admin/analytics/referrers", AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')"),
        Map.entry("GET /api/v1/admin/analytics/utm", AdminAuthority.REPORT_READ + " and hasAnyRole('ADMIN','OWNER')"),
        // 백그라운드 작업
        Map.entry("POST /api/v1/admin/jobs/cafe24-product-preflights", AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.REPORT_READ),
        Map.entry("POST /api/v1/admin/jobs/cafe24-detail-image-transfers", AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.REPORT_READ),
        Map.entry("POST /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}/image-views", AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ),
        Map.entry("GET /api/v1/admin/jobs/cafe24-detail-image-transfers/{transferJobId}", AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ),
        Map.entry("GET /api/v1/admin/jobs/cafe24-detail-image-applications/{applyJobId}", AdminAuthority.REPORT_READ + " and " + AdminAuthority.CATALOG_READ),
        Map.entry("POST /api/v1/admin/jobs/cafe24-detail-image-applications",
            AdminAuthority.CATALOG_MANAGE + " and " + AdminAuthority.CATALOG_READ + " and " + AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/jobs", AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/jobs/{jobId}", AdminAuthority.REPORT_READ),
        Map.entry("POST /api/v1/admin/jobs/{jobId}/cancel", AdminAuthority.REPORT_MANAGE),
        Map.entry("POST /api/v1/admin/jobs/{jobId}/result-download", AdminAuthority.REPORT_READ),
        // 매출 리포트 — 만들기 요청은 REPORT_MANAGE, 목록 · 상세는 REPORT_READ (#220 PR3b)
        Map.entry("POST /api/v1/admin/reports/sales", AdminAuthority.REPORT_MANAGE),
        Map.entry("POST /api/v1/admin/reports/contribution-margins", AdminAuthority.REPORT_MANAGE + " and " + AdminAuthority.COST_READ),
        Map.entry("GET /api/v1/admin/reports/contribution-margins/{reportId}", AdminAuthority.REPORT_READ + " and " + AdminAuthority.COST_READ),
        Map.entry("GET /api/v1/admin/reports/sales", AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/reports/sales/{reportId}", AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/reports/sales/scheduled-observation", AdminAuthority.REPORT_READ),
        // 운영 비서 질문 — 현재 리포트 권한과 저장된 요청자가 모두 필요하다
        Map.entry("POST /api/v1/admin/assistant/questions", AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/assistant/questions/{questionId}", AdminAuthority.REPORT_READ),
        Map.entry("POST /api/v1/admin/assistant/sales-inquiries", AdminAuthority.REPORT_READ),
        Map.entry("GET /api/v1/admin/assistant/sales-inquiries/{inquiryId}", AdminAuthority.REPORT_READ),
        // 운영 비서 탐지 결과 — 운영자 역할 ∧ 종류별 조회 권한 중 하나, 보이는 종류는 유스케이스가 다시 거른다 (#224 P3-1)
        Map.entry("GET /api/v1/admin/assistant/findings",
            AdminAuthority.OPERATOR + " and (" + AdminAuthority.FULFILLMENT_READ + " or " + AdminAuthority.ORDER_READ + " or " + AdminAuthority.SETTLEMENT_READ + ")"),
        // 운영 비서 탐지 결과 설명 — 목록 권한에 REPORT_READ 를 더한다 (#224)
        Map.entry("POST /api/v1/admin/assistant/finding-explanations", AdminAuthority.REPORT_READ + " and " + AdminAuthority.OPERATOR + " and ("
            + AdminAuthority.FULFILLMENT_READ + " or " + AdminAuthority.ORDER_READ + " or " + AdminAuthority.SETTLEMENT_READ + ")"),
        Map.entry("GET /api/v1/admin/assistant/finding-explanations/{explanationId}", AdminAuthority.REPORT_READ + " and " + AdminAuthority.OPERATOR + " and ("
            + AdminAuthority.FULFILLMENT_READ + " or " + AdminAuthority.ORDER_READ + " or " + AdminAuthority.SETTLEMENT_READ + ")"),
        // 법적 문서
        Map.entry("GET /api/v1/admin/store/customer-care-guides/{locale}", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/customer-care-guides/{locale}/draft", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/customer-care-guides/{locale}/publish", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("GET /api/v1/admin/store/legal-documents", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/legal-documents/{type}/{locale}", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/legal-documents/{type}/{locale}/draft", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/legal-documents/{type}/{locale}/publish", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("GET /api/v1/admin/store/legal-documents/{type}/{locale}/revisions", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/legal-document-templates/{type}", AdminAuthority.SETTINGS_READ),
        // 법률 문서 AI 초안 생성
        Map.entry("POST /api/v1/admin/store/legal-document-drafts/generations", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("GET /api/v1/admin/store/legal-document-drafts/generations/{jobId}", AdminAuthority.SETTINGS_READ),
        Map.entry("POST /api/v1/admin/store/legal-document-drafts/generations/{jobId}/review", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/legal-document-drafts/generations/{jobId}/cancel", AdminAuthority.SETTINGS_MANAGE),
        // 푸터 초안·게시
        Map.entry("GET /api/v1/admin/store/footer", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/footer/revisions", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/footer", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/footer/publication", AdminAuthority.SETTINGS_MANAGE),
        // 상단 메뉴 초안·게시
        Map.entry("GET /api/v1/admin/store/navigation", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/navigation/revisions", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/navigation", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/navigation/publication", AdminAuthority.SETTINGS_MANAGE),
        // 테마 초안·게시
        Map.entry("GET /api/v1/admin/store/theme", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/theme/history", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/theme", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/theme/publication", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/theme/history/{revision}/restoration", AdminAuthority.SETTINGS_MANAGE),
        // 스토어 브랜드 이미지
        Map.entry("GET /api/v1/admin/store/brand-assets", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/brand-assets/publications", AdminAuthority.SETTINGS_READ),
        Map.entry("GET /api/v1/admin/store/brand-assets/uploads/{kind}/{assetId}", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/brand-assets", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/brand-assets/publication", AdminAuthority.SETTINGS_MANAGE),
        Map.entry("POST /api/v1/admin/store/brand-assets/uploads/{kind}", AdminAuthority.SETTINGS_MANAGE),
        // 상점 프로필
        Map.entry("GET /api/v1/admin/store/profile", AdminAuthority.SETTINGS_READ),
        Map.entry("PUT /api/v1/admin/store/profile", AdminAuthority.SETTINGS_MANAGE),
        // 알림 (본인 수신함)
        Map.entry("GET /api/v1/admin/notifications", AdminAuthority.OPERATOR),
        Map.entry("GET /api/v1/admin/notifications/unread-count", AdminAuthority.OPERATOR),
        Map.entry("POST /api/v1/admin/notifications/{notificationId}/read", AdminAuthority.OPERATOR),
        Map.entry("POST /api/v1/admin/notifications/read-all", AdminAuthority.OPERATOR),
        Map.entry("GET /api/v1/admin/notifications/stream", AdminAuthority.OPERATOR),
        // 온보딩 (본인 진행)
        Map.entry("GET /api/v1/admin/onboarding/me", AdminAuthority.OPERATOR),
        Map.entry("PATCH /api/v1/admin/onboarding/me/tours/{guideKey}", AdminAuthority.OPERATOR),
        Map.entry("PUT /api/v1/admin/onboarding/me/tours/{guideKey}", AdminAuthority.OPERATOR)
    );

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("공헌이익 실행기가 등록되지 않은 기본 설정은 작업과 실행 신호를 만들지 않는다")
    void contributionMarginWaitsForAnExecutionHandler() {
        String bearer = "Bearer " + TestTokens.issuer(Instant.now()).issueAccessToken(3625L, MemberRole.OWNER).tokenValue();
        int beforeSignals = jdbc.queryForObject("select count(*) from operations.outbox", Integer.class);
        var response = mvc.post().uri("/api/v1/admin/reports/contribution-margins")
            .header(HttpHeaders.AUTHORIZATION, bearer)
            .header("Idempotency-Key", "30aaeb2c-02a7-4fd2-8a22-6231b1d53f78")
            .param("from", "2026-05-01T00:00:00Z").param("to", "2026-05-31T00:00:00Z")
            .exchange();

        assertThat(response).hasStatus(503).bodyJson().extractingPath("$.dataHeader.resultCode").isEqualTo("CONTRIBUTION_MARGIN_501");
        assertThat(response).bodyJson().extractingPath("$.dataBody").isNull();
        assertThat(jdbc.queryForObject("select count(*) from operations.job where type = 'CONTRIBUTION_MARGIN_REPORT'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from operations.outbox", Integer.class)).isEqualTo(beforeSignals);
    }

    @Test
    @DisplayName("모든 /api/v1/admin 핸들러의 @PreAuthorize 가 기능 권한 표와 같다 — 표에 없는 핸들러 · 사라진 핸들러 · 바뀐 식이 모두 실패다")
    void adminHandlersMatchAuthorityTable() {
        Map<String, String> actual = new TreeMap<>();
        handlerMapping.getHandlerMethods().forEach((mapping, handler) -> mapping.getPatternValues().stream()
            .filter(pattern -> pattern.equals(ADMIN_PREFIX) || pattern.startsWith(ADMIN_PREFIX + "/"))
            .forEach(pattern -> {
                assertThat(mapping.getMethodsCondition().getMethods()).as("%s 는 HTTP 메서드를 하나로 고정한다", pattern).hasSize(1);
                PreAuthorize preAuthorize = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
                String expression = preAuthorize == null ? "@PreAuthorize 없음" : preAuthorize.value();
                String key = mapping.getMethodsCondition().getMethods().iterator().next() + " " + pattern;
                assertThat(actual).as("%s 에 조건만 다른 핸들러가 둘이면 표 대조가 한쪽을 놓친다", key).doesNotContainKey(key);
                actual.put(key, expression);
            }));

        assertThat(actual).as("어드민 핸들러 → AdminAuthority (security-guide.md §3-1)").containsExactlyInAnyOrderEntriesOf(EXPECTED);
    }
}
