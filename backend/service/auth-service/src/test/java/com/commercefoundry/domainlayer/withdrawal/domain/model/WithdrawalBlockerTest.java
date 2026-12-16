package com.commercefoundry.domainlayer.withdrawal.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WithdrawalBlockerTest {

    @Test
    @DisplayName("선언 순서가 응답 blockers 의 고정 순서다")
    void declarationOrderIsContract() {
        assertThat(WithdrawalBlocker.values()).containsExactly(
            WithdrawalBlocker.ORDER_IN_PROGRESS,
            WithdrawalBlocker.ORDER_AWAITING_PURCHASE_CONFIRMATION,
            WithdrawalBlocker.CLAIM_IN_PROGRESS,
            WithdrawalBlocker.REFUND_UNRESOLVED);
    }

    @Test
    @DisplayName("고객 화면 metadata — code 는 enum 이름이고 표시명 · 설명이 모두 있다")
    void metadata() {
        assertThat(WithdrawalBlocker.ORDER_IN_PROGRESS.toMetadata())
            .isEqualTo(CodeNameDescriptionMetadata.of("ORDER_IN_PROGRESS", "진행 중인 주문",
                "결제 대기 · 결제 완료 · 제작 · 출고 준비 · 배송 중이거나 취소 · 반품을 요청한 주문이 있습니다."));
        assertThat(WithdrawalBlocker.REFUND_UNRESOLVED.toMetadata().name()).isEqualTo("확인이 필요한 환불");
        assertThat(WithdrawalBlocker.values()).allSatisfy(blocker -> {
            assertThat(blocker.toMetadata().code()).isEqualTo(blocker.name());
            assertThat(blocker.getDisplayName()).isNotBlank();
            assertThat(blocker.getDescription()).isNotBlank().isNotEqualTo(blocker.getDisplayName());
        });
    }

    @Test
    @DisplayName("auth 가 아는 주문 상태는 order-service OrderStatus 12개와 같은 순서다")
    void knownOrderStatuses() {
        assertThat(Arrays.stream(ObservedOrderStatus.values()).map(Enum::name).toList()).containsExactly(
            "PENDING_PAYMENT", "EXPIRED", "PAID", "MAKING", "PREPARING", "SHIPPING", "DELIVERED", "PURCHASE_CONFIRMED",
            "CANCEL_REQUESTED", "CANCELED", "RETURN_REQUESTED", "RETURNED");
    }

    @Nested
    @DisplayName("주문 상태")
    class OrderStatus {

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"EXPIRED", "CANCELED", "PURCHASE_CONFIRMED", "RETURNED"})
        @DisplayName("종결 상태는 막지 않는다")
        void settled(String status) {
            assertThat(WithdrawalBlocker.ofOrderStatus(status, true)).isEmpty();
            assertThat(WithdrawalBlocker.ofOrderStatus(status, false)).isEmpty();
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"PENDING_PAYMENT", "PAID", "MAKING", "PREPARING", "SHIPPING", "CANCEL_REQUESTED", "RETURN_REQUESTED"})
        @DisplayName("종결도 배송 완료도 아닌 상태는 진행 중 주문이다 — 플래그와 무관")
        void inProgress(String status) {
            assertThat(WithdrawalBlocker.ofOrderStatus(status, true)).contains(WithdrawalBlocker.ORDER_IN_PROGRESS);
            assertThat(WithdrawalBlocker.ofOrderStatus(status, false)).contains(WithdrawalBlocker.ORDER_IN_PROGRESS);
        }

        @Test
        @DisplayName("배송 완료는 플래그가 켜지면 구매확정 대기, 꺼지면 막지 않는다")
        void delivered() {
            assertThat(WithdrawalBlocker.ofOrderStatus("DELIVERED", true)).contains(WithdrawalBlocker.ORDER_AWAITING_PURCHASE_CONFIRMATION);
            assertThat(WithdrawalBlocker.ofOrderStatus("DELIVERED", false)).isEmpty();
        }

        @ParameterizedTest(name = "[{0}]")
        @ValueSource(strings = {"ON_HOLD", "delivered", "EXPIRED ", ""})
        @DisplayName("모르는 상태 문자열(대소문자 · 공백 다른 값 포함)은 진행 중 주문으로 센다 — fail-closed")
        void unknownIsInProgress(String status) {
            assertThat(WithdrawalBlocker.ofOrderStatus(status, false)).contains(WithdrawalBlocker.ORDER_IN_PROGRESS);
        }
    }

    @Nested
    @DisplayName("클레임")
    class Claim {

        @ParameterizedTest(name = "{0} {1}")
        @CsvSource({
            "RETURN, REFUNDED", "RETURN, COMPLETED", "RETURN, REJECTED", "RETURN, RESTORATION_FAILED",
            "CANCELLATION, REFUNDED", "CANCELLATION, COMPLETED", "CANCELLATION, REJECTED", "CANCELLATION, RESTORATION_FAILED"
        })
        @DisplayName("끝난 클레임은 막지 않는다")
        void settled(String type, String status) {
            assertThat(WithdrawalBlocker.ofClaim(type, status)).isEmpty();
        }

        @ParameterizedTest(name = "{0} {1}")
        @CsvSource({"RETURN, REQUESTED", "RETURN, APPROVED", "CANCELLATION, REQUESTED", "CANCELLATION, APPROVED"})
        @DisplayName("접수 · 승인 단계는 진행 중 클레임이다")
        void inProgress(String type, String status) {
            assertThat(WithdrawalBlocker.ofClaim(type, status)).contains(WithdrawalBlocker.CLAIM_IN_PROGRESS);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"RETURN", "CANCELLATION", "EXCHANGE"})
        @DisplayName("환불 실패는 유형과 무관하게 환불 미해결이다")
        void refundFailed(String type) {
            assertThat(WithdrawalBlocker.ofClaim(type, "REFUND_FAILED")).contains(WithdrawalBlocker.REFUND_UNRESOLVED);
        }

        @Test
        @DisplayName("모르는 상태 · 모르는 유형은 진행 중 클레임으로 센다 — 끝난 상태여도 유형을 모르면 막는다")
        void unknownIsInProgress() {
            for (List<String> claim : List.of(List.of("RETURN", "ON_HOLD"), List.of("EXCHANGE", "COMPLETED"), List.of("return", "REFUNDED"))) {
                assertThat(WithdrawalBlocker.ofClaim(claim.get(0), claim.get(1))).as(claim.toString()).contains(WithdrawalBlocker.CLAIM_IN_PROGRESS);
            }
        }
    }
}
