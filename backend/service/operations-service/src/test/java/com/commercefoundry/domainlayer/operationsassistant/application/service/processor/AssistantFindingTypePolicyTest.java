package com.commercefoundry.domainlayer.operationsassistant.application.service.processor;

import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.HIGH_VALUE_ORDER;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.OVERDUE_FULFILLMENT;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_FAILURE_SPIKE;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.PAYMENT_UNKNOWN_STUCK;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.REPEATED_CANCELLATION;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.SHARED_SHIPPING_ADDRESS;
import static com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType.UNRESOLVED_RETURN;
import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.domainlayer.operationsassistant.application.service.processor.AssistantFindingTypePolicy.AlertRecipients;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import com.commercefoundry.global.properties.AssistantFindingProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.EnumSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 탐지 종류별 정책 — 스캔과 어드민 목록이 같이 쓰는 조회 권한 · 켜짐 · 콘솔 경로 (#224 P3-1). */
class AssistantFindingTypePolicyTest {

    private static AssistantFindingTypePolicy policy(boolean scan, boolean overdue, boolean unresolvedReturn) {
        return policy(scan, overdue, unresolvedReturn, false);
    }

    private static AssistantFindingTypePolicy policy(boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown) {
        return policy(scan, overdue, unresolvedReturn, paymentUnknown, false);
    }

    private static AssistantFindingTypePolicy policy(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation
    ) {
        return policy(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, false);
    }

    private static AssistantFindingTypePolicy policy(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder
    ) {
        return policy(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, highValueOrder, false);
    }

    private static AssistantFindingTypePolicy policy(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder,
        boolean sharedShippingAddress
    ) {
        return policy(scan, overdue, unresolvedReturn, paymentUnknown, repeatedCancellation, highValueOrder, sharedShippingAddress, false);
    }

    private static AssistantFindingTypePolicy policy(
        boolean scan, boolean overdue, boolean unresolvedReturn, boolean paymentUnknown, boolean repeatedCancellation, boolean highValueOrder,
        boolean sharedShippingAddress, boolean paymentFailureSpike
    ) {
        return new AssistantFindingTypePolicy(new AssistantFindingProperties(new AssistantFindingProperties.Scan(scan, null, null, null),
            new AssistantFindingProperties.OverdueFulfillment(overdue, null, null, null, null, null),
            new AssistantFindingProperties.UnresolvedReturn(unresolvedReturn, null, null, null, null, null, null),
            new AssistantFindingProperties.PaymentUnknownStuck(paymentUnknown, null, null),
            new AssistantFindingProperties.RepeatedCancellation(repeatedCancellation, null, null, null),
            new AssistantFindingProperties.HighValueOrder(highValueOrder, null, null, null, null),
            new AssistantFindingProperties.SharedShippingAddress(sharedShippingAddress, null, null, null),
            new AssistantFindingProperties.PaymentFailureSpike(paymentFailureSpike, null, null, null, null)));
    }

    @Test
    @DisplayName("켜짐 = 공통 스캔 플래그 ∧ 그 종류의 플래그 — 종류마다 따로 판정하고, 스캔 플래그가 꺼지면 모든 종류가 꺼진다")
    void enabledNeedsTheScanFlagAndTheTypeFlag() {
        assertThat(policy(true, true, false).enabled(OVERDUE_FULFILLMENT)).isTrue();
        assertThat(policy(true, true, false).enabled(UNRESOLVED_RETURN)).isFalse();
        assertThat(policy(true, false, true).enabled(OVERDUE_FULFILLMENT)).isFalse();
        assertThat(policy(true, false, true).enabled(UNRESOLVED_RETURN)).isTrue();
        assertThat(policy(true, false, false, true).enabled(PAYMENT_UNKNOWN_STUCK)).isTrue();
        assertThat(policy(true, true, true, false).enabled(PAYMENT_UNKNOWN_STUCK)).isFalse();
        assertThat(policy(true, false, false, true).enabled(OVERDUE_FULFILLMENT)).isFalse();
        assertThat(policy(true, false, false, false, true).enabled(REPEATED_CANCELLATION)).isTrue();
        assertThat(policy(true, true, true, true, false).enabled(REPEATED_CANCELLATION)).isFalse();
        assertThat(policy(true, false, false, false, true).enabled(UNRESOLVED_RETURN)).isFalse();
        assertThat(policy(true, false, false, false, false, true).enabled(HIGH_VALUE_ORDER)).isTrue();
        assertThat(policy(true, true, true, true, true, false).enabled(HIGH_VALUE_ORDER)).isFalse();
        assertThat(policy(true, false, false, false, false, false, true).enabled(SHARED_SHIPPING_ADDRESS)).isTrue();
        assertThat(policy(true, true, true, true, true, true, false).enabled(SHARED_SHIPPING_ADDRESS)).isFalse();
        assertThat(policy(true, false, false, false, false, false, false, true).enabled(PAYMENT_FAILURE_SPIKE)).isTrue();
        assertThat(policy(true, false, false, false, false, false, false, true).enabled(PAYMENT_UNKNOWN_STUCK)).isFalse();
        assertThat(policy(true, true, true, true, true, true, true, false).enabled(PAYMENT_FAILURE_SPIKE)).isFalse();
        for (AssistantFindingType type : AssistantFindingType.values()) {
            assertThat(policy(false, true, true, true, true, true, true, true).enabled(type)).as("%s", type).isFalse();
        }
        var defaults = new AssistantFindingTypePolicy(new AssistantFindingProperties(null, null, null, null, null, null, null, null));
        for (AssistantFindingType type : AssistantFindingType.values()) {
            assertThat(defaults.enabled(type)).as("기본 OFF %s", type).isFalse();
        }
    }

    @Test
    @DisplayName("조회 권한 — 출고 지연 FULFILLMENT_READ · 미처리 반품 · 반복 취소 회원 · 고액 주문 · 같은 배송지 여러 계정 ORDER_READ · 결제 결과 미확정 · 결제 실패 급증 SETTLEMENT_READ(알림 수신자 권한)")
    void readPermissionIsTheRecipientPermission() {
        assertThat(AssistantFindingTypePolicy.readPermission(OVERDUE_FULFILLMENT)).isEqualTo(AdminPermission.FULFILLMENT_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(UNRESOLVED_RETURN)).isEqualTo(AdminPermission.ORDER_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(PAYMENT_UNKNOWN_STUCK)).isEqualTo(AdminPermission.SETTLEMENT_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(REPEATED_CANCELLATION)).isEqualTo(AdminPermission.ORDER_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(HIGH_VALUE_ORDER)).isEqualTo(AdminPermission.ORDER_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(SHARED_SHIPPING_ADDRESS)).isEqualTo(AdminPermission.ORDER_READ);
        assertThat(AssistantFindingTypePolicy.readPermission(PAYMENT_FAILURE_SPIKE)).isEqualTo(AdminPermission.SETTLEMENT_READ);
    }

    @Test
    @DisplayName("알림 수신자 — 결제 결과 미확정은 없음 · 결제 실패 급증은 대표 관리자 · 나머지는 운영자. 운영자 조회를 쓰는 종류의 권한만 auth 허용 목록 안이다")
    void eachTypeHasOneRecipientLookup() {
        assertThat(AssistantFindingTypePolicy.alertRecipients(OVERDUE_FULFILLMENT)).isEqualTo(AlertRecipients.OPERATORS);
        assertThat(AssistantFindingTypePolicy.alertRecipients(UNRESOLVED_RETURN)).isEqualTo(AlertRecipients.OPERATORS);
        assertThat(AssistantFindingTypePolicy.alertRecipients(PAYMENT_UNKNOWN_STUCK)).isEqualTo(AlertRecipients.NONE);
        assertThat(AssistantFindingTypePolicy.alertRecipients(REPEATED_CANCELLATION)).isEqualTo(AlertRecipients.OPERATORS);
        assertThat(AssistantFindingTypePolicy.alertRecipients(HIGH_VALUE_ORDER)).isEqualTo(AlertRecipients.OPERATORS);
        assertThat(AssistantFindingTypePolicy.alertRecipients(SHARED_SHIPPING_ADDRESS)).isEqualTo(AlertRecipients.OPERATORS);
        assertThat(AssistantFindingTypePolicy.alertRecipients(PAYMENT_FAILURE_SPIKE)).isEqualTo(AlertRecipients.ADMINS);
        // auth 수신자 조회(#224 P1-1, auth OperatorNotificationRecipientQueryProcessor.ALLOWED_AUTHORITIES 사본, 손으로 맞춘다 — auth 목록을 바꾸면 여기도 고친다)가 받는 권한 — SETTLEMENT_READ 는 없다.
        // 운영자 조회를 쓰는 종류만 이 목록 안의 권한이어야 하고, 목록 밖 권한(SETTLEMENT_READ)의 알림은 대표 관리자 조회로만 나간다.
        var recipientAllowList = EnumSet.of(AdminPermission.FULFILLMENT_READ, AdminPermission.ORDER_READ, AdminPermission.CS_READ,
            AdminPermission.INVENTORY_READ, AdminPermission.CATALOG_READ, AdminPermission.REPORT_READ);
        for (AssistantFindingType type : AssistantFindingType.values()) {
            var permission = AssistantFindingTypePolicy.readPermission(type);
            if (AssistantFindingTypePolicy.alertRecipients(type) == AlertRecipients.OPERATORS) {
                assertThat(recipientAllowList).as("%s", type).contains(permission);
            } else {
                assertThat(recipientAllowList).as("%s", type).doesNotContain(permission);
            }
        }
    }

    @Test
    @DisplayName("모든 종류가 조회 권한 · 원천 상세 콘솔 경로를 가진다 — 종류를 더하면 switch 가 컴파일로 요구한다")
    void everyTypeHasAReadPermissionAndALink() {
        assertThat(AssistantFindingTypePolicy.linkPath(OVERDUE_FULFILLMENT, 7001L)).isEqualTo("/admin/orders/7001");
        assertThat(AssistantFindingTypePolicy.linkPath(UNRESOLVED_RETURN, 8001L)).isEqualTo("/admin/claims/8001");
        // 결제 상세 화면이 없어 결제 목록의 결과 미확정 필터로 고정 — 결제 아이디(PG 주문번호와 같은 값)를 경로에 넣지 않는다.
        assertThat(AssistantFindingTypePolicy.linkPath(PAYMENT_UNKNOWN_STUCK, 9_007_199_254_740_993L)).isEqualTo("/admin/payments?status=UNKNOWN");
        // 회원 필터 화면이 없어 취소 클레임 목록으로 고정 — 회원 아이디를 경로에 넣지 않는다.
        assertThat(AssistantFindingTypePolicy.linkPath(REPEATED_CANCELLATION, 9_007_199_254_740_993L)).isEqualTo("/admin/claims?type=CANCELLATION");
        // 목록 행은 그 주문의 상세를 연다 — 건수만 싣는 알림의 링크(탐지 결과 목록)와 다르다.
        assertThat(AssistantFindingTypePolicy.linkPath(HIGH_VALUE_ORDER, 7002L)).isEqualTo("/admin/orders/7002");
        assertThat(AssistantFindingTypePolicy.linkPath(SHARED_SHIPPING_ADDRESS, 7003L)).isEqualTo("/admin/orders/7003");
        // 통화 단위 결과라 결제 목록의 결제 실패 필터로 고정 — 알림도 같은 화면을 연다.
        assertThat(AssistantFindingTypePolicy.linkPath(PAYMENT_FAILURE_SPIKE, 1L)).isEqualTo("/admin/payments?status=FAILED")
            .isEqualTo(PaymentFailureSpikeFindingProcessor.LINK_PATH);
        for (AssistantFindingType type : AssistantFindingType.values()) {
            assertThat(AssistantFindingTypePolicy.readPermission(type)).isNotNull();
            assertThat(AssistantFindingTypePolicy.linkPath(type, 1L)).startsWith("/admin/");
        }
    }
}
