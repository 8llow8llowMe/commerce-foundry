package com.commercefoundry.domainlayer.order.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.ClaimStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.OrderStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.RefundFailure;
import com.commercefoundry.domainlayer.order.application.port.out.MemberOrderObservationQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.Claim.Status;
import com.commercefoundry.domainlayer.order.domain.model.Claim.Type;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2) — 주문 상태 0 채우기 · enum 순서, 클레임 분류 · 합치기 · 정렬, 마이크로초 관측 시각. */
class MemberOrderObservationProcessorTest {

    private static final long MEMBER_ID = 42;
    private static final Instant NOW = Instant.parse("2026-12-15T01:00:00.123456789Z");

    private final MemberOrderObservationQueryPort port = mock(MemberOrderObservationQueryPort.class);
    private final MemberOrderObservationProcessor processor = new MemberOrderObservationProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    @DisplayName("주문 상태는 전 값을 enum 순서로 0 건까지 채우고, 관측 시각은 마이크로초로 자른다")
    void fillsEveryOrderStatusInEnumOrder() {
        when(port.countOrdersByStatus(MEMBER_ID)).thenReturn(List.of(
            new MemberOrderStatusCountQueryResult(OrderStatus.DELIVERED, 2),
            new MemberOrderStatusCountQueryResult(OrderStatus.PENDING_PAYMENT, 1),
            new MemberOrderStatusCountQueryResult(OrderStatus.EXPIRED, 3)));
        when(port.countClaimsByStatus(MEMBER_ID)).thenReturn(List.of());

        MemberOrderObservationInfo info = processor.observe(MEMBER_ID);

        assertThat(info.observedAt()).isEqualTo(Instant.parse("2026-12-15T01:00:00.123456Z"));
        assertThat(info.orderStatusCounts()).extracting(OrderStatusCount::status).containsExactly(OrderStatus.values());
        assertThat(info.orderStatusCounts()).filteredOn(count -> count.count() > 0).containsExactly(
            new OrderStatusCount(OrderStatus.PENDING_PAYMENT, 1),
            new OrderStatusCount(OrderStatus.EXPIRED, 3),
            new OrderStatusCount(OrderStatus.DELIVERED, 2));
        assertThat(info.claimStatusCounts()).isEmpty();
        verify(port).countOrdersByStatus(MEMBER_ID);
        verify(port).countClaimsByStatus(MEMBER_ID);
        verifyNoMoreInteractions(port);
    }

    @Test
    @DisplayName("주문이 없으면 주문 상태는 모두 0 이고 클레임은 빈 목록이다")
    void emptyMemberIsAllZero() {
        when(port.countOrdersByStatus(MEMBER_ID)).thenReturn(List.of());
        when(port.countClaimsByStatus(MEMBER_ID)).thenReturn(List.of());

        MemberOrderObservationInfo info = processor.observe(MEMBER_ID);

        assertThat(info.orderStatusCounts()).hasSize(OrderStatus.values().length).allSatisfy(count -> assertThat(count.count()).isZero());
        assertThat(info.claimStatusCounts()).isEmpty();
    }

    @Test
    @DisplayName("REFUND_FAILED 만 UNCONFIRMED · WAITING · OTHER 로 나누고, 같은 분류는 합치며, 유형 · 상태 · 분류 enum 순서로 낸다")
    void classifiesRefundFailuresAndSortsByEnumOrder() {
        when(port.countOrdersByStatus(MEMBER_ID)).thenReturn(List.of());
        when(port.countClaimsByStatus(MEMBER_ID)).thenReturn(List.of(
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.RESTORATION_FAILED, null, 1),
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.REFUND_FAILED, "PAYMENT_012", 2),
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.REFUND_FAILED, Claim.REFUND_BLOCKED_CODE, 1),
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.REFUND_FAILED, "PAYMENT_017", 3),
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED, 4),
            new MemberClaimStatusCountQueryResult(Type.CANCELLATION, Status.REQUESTED, null, 5),
            new MemberClaimStatusCountQueryResult(Type.RETURN, Status.REFUND_FAILED, Claim.REFUND_UNCONFIRMED, 1),
            new MemberClaimStatusCountQueryResult(Type.RETURN, Status.APPROVED, null, 2)));

        MemberOrderObservationInfo info = processor.observe(MEMBER_ID);

        assertThat(info.claimStatusCounts()).containsExactly(
            new ClaimStatusCount(Type.RETURN, Status.APPROVED, null, 2),
            new ClaimStatusCount(Type.RETURN, Status.REFUND_FAILED, RefundFailure.UNCONFIRMED, 1),
            new ClaimStatusCount(Type.CANCELLATION, Status.REQUESTED, null, 5),
            new ClaimStatusCount(Type.CANCELLATION, Status.REFUND_FAILED, RefundFailure.UNCONFIRMED, 4),
            new ClaimStatusCount(Type.CANCELLATION, Status.REFUND_FAILED, RefundFailure.WAITING, 1),
            new ClaimStatusCount(Type.CANCELLATION, Status.REFUND_FAILED, RefundFailure.OTHER, 5),
            new ClaimStatusCount(Type.CANCELLATION, Status.RESTORATION_FAILED, null, 1));
    }

    @Test
    @DisplayName("REFUND_FAILED 가 아니면 실패 코드가 와도 분류하지 않는다")
    void doesNotClassifyOtherStatuses() {
        when(port.countOrdersByStatus(MEMBER_ID)).thenReturn(List.of());
        when(port.countClaimsByStatus(MEMBER_ID)).thenReturn(List.of(
            new MemberClaimStatusCountQueryResult(Type.RETURN, Status.RESTORATION_FAILED, Claim.REFUND_UNCONFIRMED, 1),
            new MemberClaimStatusCountQueryResult(Type.RETURN, Status.RESTORATION_FAILED, "RESTORATION_UNCONFIRMED", 2)));

        assertThat(processor.observe(MEMBER_ID).claimStatusCounts())
            .containsExactly(new ClaimStatusCount(Type.RETURN, Status.RESTORATION_FAILED, null, 3));
    }

    @Test
    @DisplayName("응답 분류는 도메인 정본 Claim.refundFailureKindOf 와 1:1 로 대응한다 — UNCONFIRMED · WAITING · 종결 거절(OTHER), 그 밖의 상태는 null")
    void refundFailureFollowsDomainClassification() {
        List<String> codes = Arrays.asList(null, Claim.REFUND_UNCONFIRMED, Claim.REFUND_BLOCKED_CODE, Claim.RESTORATION_UNCONFIRMED, "PAYMENT_017",
            "PAYMENT_101");
        Map<Claim.RefundFailureKind, RefundFailure> seen = new EnumMap<>(Claim.RefundFailureKind.class);
        for (Status status : Status.values()) {
            for (String code : codes) {
                Claim.RefundFailureKind kind = Claim.refundFailureKindOf(status, code);
                RefundFailure mapped = MemberOrderObservationProcessor.refundFailure(status, code);
                assertThat(mapped == null).as("%s/%s", status, code).isEqualTo(kind == null);
                if (kind != null) {
                    assertThat(seen.putIfAbsent(kind, mapped)).as("한 분류는 한 응답 값으로만 간다: %s", kind).isIn(null, mapped);
                }
            }
        }
        assertThat(seen).containsExactlyInAnyOrderEntriesOf(Map.of(
            Claim.RefundFailureKind.UNCONFIRMED, RefundFailure.UNCONFIRMED,
            Claim.RefundFailureKind.WAITING, RefundFailure.WAITING,
            Claim.RefundFailureKind.REJECTED, RefundFailure.OTHER));
        assertThat(Claim.refundFailureKindOf(Status.REFUND_FAILED, null)).as("저장 행의 빈 실패 코드도 종결 거절로 본다").isEqualTo(Claim.RefundFailureKind.REJECTED);
        assertThat(RefundFailure.values()).as("응답 분류가 늘면 도메인 분류도 같이 늘린다").hasSameSizeAs(Claim.RefundFailureKind.values());
    }
}
