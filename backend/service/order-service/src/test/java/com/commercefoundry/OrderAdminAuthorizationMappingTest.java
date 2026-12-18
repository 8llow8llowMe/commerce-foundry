package com.commercefoundry;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.security.principal.AdminAuthority;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * order-service 어드민 핸들러 → 기능 권한 표 (#587, {@code security-guide.md} §3-1). 실제 MVC 매핑의 {@code /api/v1/admin/**} 핸들러를 모두 모아
 * (HTTP 메서드, 경로) → {@code @PreAuthorize} 식을 아래 표와 양방향으로 대조한다 — 표에 없는 새 핸들러, 사라진 핸들러, 식이 바뀐 핸들러가 모두 실패다.
 * 새 어드민 핸들러를 더하면 이 표에 권한을 정해 적는다. 조회는 {@code *_READ}, 변경은 {@code *_MANAGE} 이고 {@code MANAGE} 가 {@code READ} 를 포함하지 않는다.
 *
 * <p>애노테이션은 {@code OrderServiceApplicationTests} · {@code OrderServiceSecuritySmokeTest} 와 같아 컨텍스트를 같이 쓴다.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class OrderAdminAuthorizationMappingTest {

    private static final String ADMIN_PREFIX = "/api/v1/admin";

    /** 주문 = ORDER. 클레임(반품 접수) 조회도 주문 업무라 ORDER_READ — STAFF 도 본다. */
    private static final Map<String, String> EXPECTED = Map.ofEntries(
        // 주문
        Map.entry("GET /api/v1/admin/orders", AdminAuthority.ORDER_READ),
        Map.entry("GET /api/v1/admin/orders/{orderId}", AdminAuthority.ORDER_READ),
        Map.entry("PATCH /api/v1/admin/orders/{orderId}/status", AdminAuthority.ORDER_MANAGE),
        Map.entry("POST /api/v1/admin/orders/status-changes", AdminAuthority.ORDER_MANAGE),
        // 클레임
        Map.entry("GET /api/v1/admin/claims", AdminAuthority.ORDER_READ),
        Map.entry("GET /api/v1/admin/claims/{claimId}", AdminAuthority.ORDER_READ),
        Map.entry("GET /api/v1/admin/claims/manual-refund-reconciliations", AdminAuthority.SETTLEMENT_READ),
        // 결제 후 취소 다시 시도(#17 A2b) — 같은 금액 · 같은 접수로 자동 처리를 다시 돌린다. 사용자 결정(2026-11-06)으로 ORDER_MANAGE
        Map.entry("POST /api/v1/admin/claims/{claimId}/retries", AdminAuthority.ORDER_MANAGE),
        // 반품 승인 · 거절(#17 B2c-2) — 검수 결과로 결정하고 환불액은 서버가 계산 · 대조한다. 주문 처리 업무라 ORDER_MANAGE
        Map.entry("POST /api/v1/admin/claims/{claimId}/return-approval", AdminAuthority.ORDER_MANAGE),
        Map.entry("POST /api/v1/admin/claims/{claimId}/return-rejection", AdminAuthority.ORDER_MANAGE),
        // 수동 환불 확정 · 복원 생략 종결(#17 A3) — PG 를 부르지 않고 돈 · 재고 기록을 운영자 판단으로 닫는다. 대표만(SETTLEMENT_MANAGE)
        Map.entry("POST /api/v1/admin/claims/{claimId}/refund-confirmation", AdminAuthority.SETTLEMENT_MANAGE),
        Map.entry("POST /api/v1/admin/claims/{claimId}/completion", AdminAuthority.SETTLEMENT_MANAGE),
        // 결제 후 취소 거절(#17 A4) — 돈 기록을 닫는 새 결정이고 payment 원장에 되돌릴 수 없는 무환불 봉인을 쓴다. 같은 클레임의 환불 확정과 같이 대표만
        Map.entry("POST /api/v1/admin/claims/{claimId}/cancellation-rejection", AdminAuthority.SETTLEMENT_MANAGE),
        // '환불 없음' 수동 확정(#795) — 결제사 조회로 확인할 수 없는 결제를 대표의 화면 확인으로 payment 에 되돌릴 수 없게 봉인하고 취소를 거절한다. 대표만
        Map.entry("POST /api/v1/admin/claims/{claimId}/no-refund-confirmation", AdminAuthority.SETTLEMENT_MANAGE),
        // 주문 정리(#695 PR-3) — 미리보기는 돈 대조(결제 총액 · 기록된 환불 합)를 보이는 정산 조회라 SETTLEMENT_READ, 실행은 운영자 판단으로 주문 · 클레임 · 재고 기록을 닫아 대표만
        Map.entry("GET /api/v1/admin/claims/{claimId}/order-settlement", AdminAuthority.SETTLEMENT_READ),
        Map.entry("POST /api/v1/admin/claims/{claimId}/order-settlement", AdminAuthority.SETTLEMENT_MANAGE)
    );

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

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
