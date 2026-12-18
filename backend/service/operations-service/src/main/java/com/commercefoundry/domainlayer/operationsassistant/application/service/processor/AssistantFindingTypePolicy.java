package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탐지 종류별 정책 한 곳 (#224 P3-1) — 조회 권한 · 켜짐 · 원천 상세 콘솔 경로. 정기 스캔({@code AssistantFindingScanSchedulerFacade} 의 켜짐 · 알림 수신자 권한)과
 * 어드민 목록({@link AssistantFindingQueryProcessor} 의 보이는 종류 · 콘솔 경로)이 같은 판정을 쓴다 — 두 곳이 따로 판정하면 스캔이 돌지 않는 종류가 목록에 보이거나
 * 알림 수신자와 목록 조회자가 어긋난다.
 *
 * <p>종류를 더할 때 아래 세 switch 가 컴파일 오류로 조회 권한 · 플래그 · 콘솔 경로를 정하라고 요구한다. 조회 권한은 그 종류의 {@code linkPath} 화면을 여는 권한을
 * 포함해야 한다(출고 지연 → 주문 상세는 {@code ORDER_READ} 도 필요, {@code security-guide.md} §3-1). 어드민 목록 컨트롤러의 {@code @PreAuthorize} 식은
 * 모든 종류의 조회 권한을 {@code or} 로 담는다 — 새 권한을 쓰는 종류를 더하면 그 식도 고친다({@code AssistantFindingAdminControllerTest} 가 대조한다).
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingTypePolicy {

    private final AssistantFindingProperties properties;

    /** 종류별 조회 권한 = 그 종류의 알림 수신자 권한(출고 지연 {@code FULFILLMENT_READ} · 미처리 반품 {@code ORDER_READ}). */
    public static AdminPermission readPermission(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> AdminPermission.FULFILLMENT_READ;
            case UNRESOLVED_RETURN -> AdminPermission.ORDER_READ;
        };
    }

    /**
     * 정기 스캔이 이 종류를 도는가 — 공통 스캔 플래그({@code scan.enabled}, 스케줄러 등록)와 그 종류의 플래그가 모두 켜짐이다.
     * 스캔 Facade 는 이것이 거짓인 종류의 락도 잡지 않고, 어드민 목록은 거짓인 종류의 OPEN 을 숨긴다(닫히지 않고 남으므로).
     */
    public boolean enabled(AssistantFindingType type) {
        if (!properties.scan().enabled()) {
            return false;
        }
        return switch (type) {
            case OVERDUE_FULFILLMENT -> properties.overdueFulfillment().enabled();
            case UNRESOLVED_RETURN -> properties.unresolvedReturn().enabled();
        };
    }

    /** 원천 상세 콘솔 경로. 알림 링크와 같이 {@code /admin} 아래로 적는다 — 콘솔은 앞의 {@code /admin} 한 마디를 떼어 연다. */
    public static String linkPath(AssistantFindingType type, long sourceId) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> "/admin/orders/" + sourceId;
            case UNRESOLVED_RETURN -> "/admin/claims/" + sourceId;
        };
    }
}
