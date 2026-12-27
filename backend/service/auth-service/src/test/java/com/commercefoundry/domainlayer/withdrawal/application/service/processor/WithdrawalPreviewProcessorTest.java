package com.commercefoundry.domainlayer.withdrawal.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.commercefoundry.domainlayer.member.domain.model.SocialProvider;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalErrorCode;
import com.commercefoundry.domainlayer.withdrawal.application.exception.WithdrawalException;
import com.commercefoundry.domainlayer.withdrawal.application.info.WithdrawalPreviewInfo;
import com.commercefoundry.domainlayer.withdrawal.application.info.WithdrawalPreviewInfo.Blocker;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.MemberOrderObservationPort;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.ClaimStatusCount;
import com.commercefoundry.domainlayer.withdrawal.application.port.out.query.MemberOrderObservationQueryResult.OrderStatusCount;
import com.commercefoundry.domainlayer.withdrawal.domain.model.ObservedOrderStatus;
import com.commercefoundry.domainlayer.withdrawal.domain.model.WithdrawalBlocker;
import com.commercefoundry.global.properties.WithdrawalProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WithdrawalPreviewProcessorTest {

    private static final long MEMBER_ID = 4_611_686_018_427_387_904L;
    private static final Instant OBSERVED_AT = Instant.parse("2026-12-01T00:00:00Z");

    private final MemberOrderObservationPort port = mock(MemberOrderObservationPort.class);

    private WithdrawalPreviewProcessor processor(boolean blockDeliveredOrders) {
        return new WithdrawalPreviewProcessor(port, new WithdrawalProperties(false, blockDeliveredOrders, Duration.ofMinutes(10)));
    }

    /** 아는 12개 상태를 모두 0 건으로 두고 주어진 상태만 건수를 채운 완결 목록. */
    private static List<OrderStatusCount> orders(Map<String, Long> counts) {
        List<OrderStatusCount> result = new ArrayList<>(Arrays.stream(ObservedOrderStatus.values())
            .map(status -> new OrderStatusCount(status.name(), counts.getOrDefault(status.name(), 0L)))
            .toList());
        counts.keySet().stream().filter(status -> ObservedOrderStatus.parse(status).isEmpty())
            .forEach(unknown -> result.add(new OrderStatusCount(unknown, counts.get(unknown))));
        return result;
    }

    private static MemberOrderObservationQueryResult observation(Map<String, Long> orderCounts, List<ClaimStatusCount> claims) {
        return new MemberOrderObservationQueryResult(OBSERVED_AT, orders(orderCounts), claims);
    }

    /** 실행 판정({@code isWithdrawable})이 어느 관측에서도 미리보기와 갈라지지 않는지 함께 본다. */
    private WithdrawalPreviewInfo preview(boolean blockDeliveredOrders, MemberOrderObservationQueryResult observation) {
        given(port.observe(MEMBER_ID)).willReturn(observation);
        WithdrawalPreviewInfo info = processor(blockDeliveredOrders).preview(MEMBER_ID, List.of());
        assertThat(processor(blockDeliveredOrders).isWithdrawable(MEMBER_ID)).isEqualTo(info.withdrawable());
        return info;
    }

    @Test
    @DisplayName("종결 주문 · 끝난 클레임만 있으면 탈퇴할 수 있고 blockers 는 비어 있다")
    void settledOnly() {
        WithdrawalPreviewInfo info = preview(true, observation(
            Map.of("EXPIRED", 2L, "CANCELED", 1L, "PURCHASE_CONFIRMED", 5L, "RETURNED", 1L),
            List.of(new ClaimStatusCount("RETURN", "COMPLETED", null, 1), new ClaimStatusCount("CANCELLATION", "REFUNDED", null, 2),
                new ClaimStatusCount("CANCELLATION", "REJECTED", null, 1), new ClaimStatusCount("RETURN", "RESTORATION_FAILED", null, 1))));

        assertThat(info.withdrawable()).isTrue();
        assertThat(info.blockers()).isEmpty();
    }

    @Test
    @DisplayName("주문 · 클레임이 하나도 없는 회원(전 상태 0 건)은 탈퇴할 수 있다")
    void noOrders() {
        assertThat(preview(true, observation(Map.of(), List.of())).withdrawable()).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"PENDING_PAYMENT", "PAID", "MAKING", "PREPARING", "SHIPPING", "CANCEL_REQUESTED", "RETURN_REQUESTED"})
    @DisplayName("비종결 주문 상태 하나만 있어도 ORDER_IN_PROGRESS 로 막는다")
    void eachInProgressStatus(String status) {
        WithdrawalPreviewInfo info = preview(true, observation(Map.of(status, 3L), List.of()));

        assertThat(info.withdrawable()).isFalse();
        assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.ORDER_IN_PROGRESS, 3));
    }

    @Test
    @DisplayName("진행 중 주문 수는 상태별 수의 합이다")
    void inProgressSums() {
        WithdrawalPreviewInfo info = preview(true, observation(Map.of("PAID", 1L, "SHIPPING", 2L, "RETURN_REQUESTED", 4L), List.of()));

        assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.ORDER_IN_PROGRESS, 7));
    }

    @Nested
    @DisplayName("배송 완료(DELIVERED) 플래그")
    class DeliveredFlag {

        @Test
        @DisplayName("켜져 있으면 ORDER_AWAITING_PURCHASE_CONFIRMATION 으로 막는다")
        void on() {
            WithdrawalPreviewInfo info = preview(true, observation(Map.of("DELIVERED", 2L), List.of()));

            assertThat(info.withdrawable()).isFalse();
            assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.ORDER_AWAITING_PURCHASE_CONFIRMATION, 2));
        }

        @Test
        @DisplayName("꺼져 있으면 막지 않는다 — 다른 사유는 그대로 센다")
        void off() {
            assertThat(preview(false, observation(Map.of("DELIVERED", 2L), List.of())).withdrawable()).isTrue();

            WithdrawalPreviewInfo mixed = preview(false, observation(Map.of("DELIVERED", 2L, "PAID", 1L), List.of()));
            assertThat(mixed.blockers()).containsExactly(new Blocker(WithdrawalBlocker.ORDER_IN_PROGRESS, 1));
        }
    }

    @Nested
    @DisplayName("클레임")
    class Claims {

        @Test
        @DisplayName("접수(REQUESTED) · 승인(APPROVED) 클레임은 CLAIM_IN_PROGRESS 로 클레임 수를 센다")
        void requestedAndApproved() {
            WithdrawalPreviewInfo info = preview(true, observation(Map.of(), List.of(
                new ClaimStatusCount("CANCELLATION", "REQUESTED", null, 1), new ClaimStatusCount("RETURN", "REQUESTED", null, 2),
                new ClaimStatusCount("RETURN", "APPROVED", null, 3))));

            assertThat(info.withdrawable()).isFalse();
            assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.CLAIM_IN_PROGRESS, 6));
        }

        @Test
        @DisplayName("환불 실패는 분류(UNCONFIRMED · WAITING · OTHER · null)와 무관하게 모두 REFUND_UNRESOLVED 다")
        void refundFailedAnyKind() {
            WithdrawalPreviewInfo info = preview(true, observation(Map.of(), List.of(
                new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "UNCONFIRMED", 1),
                new ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "WAITING", 2),
                new ClaimStatusCount("RETURN", "REFUND_FAILED", "OTHER", 4),
                new ClaimStatusCount("RETURN", "REFUND_FAILED", null, 8),
                new ClaimStatusCount("RETURN", "REFUND_FAILED", "NEW_KIND", 16))));

            assertThat(info.withdrawable()).isFalse();
            assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.REFUND_UNRESOLVED, 31));
        }
    }

    @Test
    @DisplayName("모르는 주문 상태 · 클레임 상태 · 클레임 유형은 막는다 — fail-closed")
    void unknownValuesFailClosed() {
        WithdrawalPreviewInfo info = preview(false, observation(Map.of("ON_HOLD", 1L), List.of(
            new ClaimStatusCount("RETURN", "ESCALATED", null, 1), new ClaimStatusCount("EXCHANGE", "COMPLETED", null, 1))));

        assertThat(info.withdrawable()).isFalse();
        assertThat(info.blockers()).containsExactly(new Blocker(WithdrawalBlocker.ORDER_IN_PROGRESS, 1), new Blocker(WithdrawalBlocker.CLAIM_IN_PROGRESS, 2));
    }

    @Test
    @DisplayName("모르는 주문 상태가 0 건이면 막지 않는다")
    void unknownZeroIgnored() {
        assertThat(preview(true, observation(Map.of("ON_HOLD", 0L), List.of())).withdrawable()).isTrue();
    }

    @Test
    @DisplayName("blockers 는 고정 순서이고 0 건 사유는 빠진다 — 입력 순서와 무관")
    void fixedOrder() {
        WithdrawalPreviewInfo info = preview(true, observation(Map.of("DELIVERED", 1L, "PAID", 2L), List.of(
            new ClaimStatusCount("RETURN", "REFUND_FAILED", "OTHER", 1), new ClaimStatusCount("RETURN", "APPROVED", null, 1))));

        assertThat(info.blockers()).extracting(Blocker::code).containsExactly(
            WithdrawalBlocker.ORDER_IN_PROGRESS, WithdrawalBlocker.ORDER_AWAITING_PURCHASE_CONFIRMATION,
            WithdrawalBlocker.CLAIM_IN_PROGRESS, WithdrawalBlocker.REFUND_UNRESOLVED);

        WithdrawalPreviewInfo partial = preview(true, observation(Map.of(), List.of(
            new ClaimStatusCount("RETURN", "REFUND_FAILED", "OTHER", 1), new ClaimStatusCount("RETURN", "COMPLETED", null, 1))));
        assertThat(partial.blockers()).containsExactly(new Blocker(WithdrawalBlocker.REFUND_UNRESOLVED, 1));
    }

    @Test
    @DisplayName("간편 로그인 제공자는 중복 없이 제공자 선언 순서의 이름이다")
    void socialProviders() {
        given(port.observe(MEMBER_ID)).willReturn(observation(Map.of(), List.of()));

        WithdrawalPreviewInfo info = processor(true).preview(MEMBER_ID, List.of(SocialProvider.NAVER, SocialProvider.KAKAO, SocialProvider.NAVER));

        assertThat(info.socialProviders()).containsExactly("kakao", "naver");
    }

    @Test
    @DisplayName("관측하지 못하면 AUTH_065 가 그대로 올라간다 — 0 건 · 탈퇴 가능으로 바꾸지 않는다")
    void observationFailurePropagates() {
        given(port.observe(MEMBER_ID)).willThrow(new WithdrawalException(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));

        assertThatThrownBy(() -> processor(true).preview(MEMBER_ID, List.of()))
            .isInstanceOfSatisfying(WithdrawalException.class,
                exception -> assertThat(exception.getErrorCode()).isEqualTo(WithdrawalErrorCode.WITHDRAWAL_CHECK_UNAVAILABLE));
        assertThatThrownBy(() -> processor(true).isWithdrawable(MEMBER_ID)).isInstanceOf(WithdrawalException.class);
    }
}
