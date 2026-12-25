package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 탐지 종류별 정책 한 곳 (#224 P3-1) — 조회 권한 · 알림 수신자 · 켜짐 · 원천 상세 콘솔 경로. 정기 스캔({@code AssistantFindingScanSchedulerFacade} 의 켜짐 · 알림 수신자 권한)과
 * 어드민 목록({@link AssistantFindingQueryProcessor} 의 보이는 종류 · 콘솔 경로)이 같은 판정을 쓴다 — 두 곳이 따로 판정하면 스캔이 돌지 않는 종류가 목록에 보이거나
 * 알림 수신자와 목록 조회자가 어긋난다.
 *
 * <p>종류를 더할 때 아래 네 switch 가 컴파일 오류로 조회 권한 · 알림 수신자 · 플래그 · 콘솔 경로를 정하라고 요구한다. 조회 권한은 그 종류의 {@code linkPath} 화면을 여는 권한을
 * 포함해야 한다(출고 지연 → 주문 상세는 {@code ORDER_READ} 도 필요, {@code security-guide.md} §3-1). 어드민 목록 컨트롤러의 {@code @PreAuthorize} 식은
 * 모든 종류의 조회 권한을 {@code or} 로 담는다 — 새 권한을 쓰는 종류를 더하면 그 식도 고친다({@code AssistantFindingAdminControllerTest} 가 대조한다).
 */
@Component
@RequiredArgsConstructor
public class AssistantFindingTypePolicy {

    private final AssistantFindingProperties properties;

    /**
     * 종류별 조회 권한(출고 지연 {@code FULFILLMENT_READ} · 미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 {@code ORDER_READ} ·
     * 결제 결과 미확정 · 결제 실패 급증 {@code SETTLEMENT_READ}).
     * 알림을 보내는 종류에서는 알림 수신자 권한이기도 하다. 어느 수신자 조회를 쓰는지는 {@link #alertRecipients} 가 정한다.
     */
    public static AdminPermission readPermission(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> AdminPermission.FULFILLMENT_READ;
            case UNRESOLVED_RETURN -> AdminPermission.ORDER_READ;
            case PAYMENT_UNKNOWN_STUCK -> AdminPermission.SETTLEMENT_READ;
            case REPEATED_CANCELLATION -> AdminPermission.ORDER_READ;
            case HIGH_VALUE_ORDER -> AdminPermission.ORDER_READ;
            case SHARED_SHIPPING_ADDRESS -> AdminPermission.ORDER_READ;
            case PAYMENT_FAILURE_SPIKE -> AdminPermission.SETTLEMENT_READ;
        };
    }

    /**
     * 정기 스캔이 이 종류의 요약 알림을 누구에게 보내는가 — 그래서 notification 의 어느 수신자 조회를 부르는가. 두 조회 모두 {@link #readPermission} 권한으로 묻는다.
     * 결제 결과 미확정은 notification 의 결제 이상 알림(ADMIN · OWNER)이 이미 같은 사건을 알리므로 목록 전용이다 — 수신자 조회 · 알림 저장 · 전달을 모두 하지 않는다.
     * 결제 실패 급증은 그 알림이 {@code FAILED} 를 보지 않아 여기서 알린다.
     */
    public static AlertRecipients alertRecipients(AssistantFindingType type) {
        return switch (type) {
            case OVERDUE_FULFILLMENT, UNRESOLVED_RETURN, REPEATED_CANCELLATION, HIGH_VALUE_ORDER, SHARED_SHIPPING_ADDRESS -> AlertRecipients.OPERATORS;
            case PAYMENT_FAILURE_SPIKE -> AlertRecipients.ADMINS;
            case PAYMENT_UNKNOWN_STUCK -> AlertRecipients.NONE;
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
            case PAYMENT_UNKNOWN_STUCK -> properties.paymentUnknownStuck().enabled();
            case REPEATED_CANCELLATION -> properties.repeatedCancellation().enabled();
            case HIGH_VALUE_ORDER -> properties.highValueOrder().enabled();
            case SHARED_SHIPPING_ADDRESS -> properties.sharedShippingAddress().enabled();
            case PAYMENT_FAILURE_SPIKE -> properties.paymentFailureSpike().enabled();
        };
    }

    /**
     * 원천 상세 콘솔 경로. 알림 링크와 같이 {@code /admin} 아래로 적는다 — 콘솔은 앞의 {@code /admin} 한 마디를 떼어 연다.
     * 결제 결과 미확정은 콘솔에 결제 상세 화면이 없어 결제 목록의 결과 미확정 필터 {@code /admin/payments?status=UNKNOWN} 으로 고정하고 결제 아이디(PG 주문번호와 같은 값)를 경로에 넣지 않는다.
     * 반복 취소 회원은 회원 필터 화면이 없어 취소 클레임 목록 {@code /admin/claims?type=CANCELLATION} 으로 고정하고 회원 아이디를 경로에 넣지 않는다.
     * 고액 주문은 행마다 주문 상세를 연다 — 건수만 싣는 알림은 따로 탐지 결과 목록을 연다({@link HighValueOrderFindingProcessor#LINK_PATH}).
     * 같은 배송지 여러 계정도 같다 — 행마다 대표 주문의 상세를 연다. 그 화면에서도 이름 · 연락처 · 상세 주소 · 배송 메모는 가려진 채 보인다.
     * 결제 실패 급증은 통화 단위 결과라 여는 상세가 없다 — 결제 목록의 결제 실패 필터 {@code /admin/payments?status=FAILED} 로 고정하고 알림도 같은 화면을 연다.
     */
    public static String linkPath(AssistantFindingType type, long sourceId) {
        return switch (type) {
            case OVERDUE_FULFILLMENT -> "/admin/orders/" + sourceId;
            case UNRESOLVED_RETURN -> "/admin/claims/" + sourceId;
            case PAYMENT_UNKNOWN_STUCK -> "/admin/payments?status=UNKNOWN";
            case REPEATED_CANCELLATION -> "/admin/claims?type=CANCELLATION";
            case HIGH_VALUE_ORDER -> "/admin/orders/" + sourceId;
            case SHARED_SHIPPING_ADDRESS -> "/admin/orders/" + sourceId;
            case PAYMENT_FAILURE_SPIKE -> PaymentFailureSpikeFindingProcessor.LINK_PATH;
        };
    }

    /** 알림 수신자 조회의 종류. */
    public enum AlertRecipients {
        /** 알림 없음 — 수신자를 묻지 않는다. */
        NONE,
        /** 그 조회 권한을 가진 활성 운영자 전체(매니저 · 스태프 포함, auth {@code operator-notification-recipients}). 권한은 그 조회의 허용 목록 안이어야 한다. */
        OPERATORS,
        /**
         * 그 조회 권한을 가진 활성 대표 관리자(ADMIN · OWNER, auth {@code admin-notification-recipients}). 대표 전용 권한({@code SETTLEMENT_READ})의 종류가 쓴다 —
         * 그 권한을 운영자 조회의 허용 목록에 넣지 않아 대표 전용 범위가 넓어지지 않게 한다.
         */
        ADMINS
    }
}
