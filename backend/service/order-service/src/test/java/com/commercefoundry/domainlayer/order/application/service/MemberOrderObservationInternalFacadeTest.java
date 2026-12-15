package com.commercefoundry.domainlayer.order.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.MemberOrderObservationInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.presenter.MemberOrderObservationInternalPresenter;
import com.commercefoundry.domainlayer.order.application.exception.OrderErrorCode;
import com.commercefoundry.domainlayer.order.application.exception.OrderException;
import com.commercefoundry.domainlayer.order.application.port.out.MemberOrderObservationQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.service.processor.MemberOrderObservationProcessor;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

/** 회원 범위 주문 · 클레임 상태 관측(#884 BE-2) — 응답은 상태 코드 문자열과 건수뿐이고, DB · 트랜잭션 실패는 원인 없는 503 ORDER_071 이다. */
class MemberOrderObservationInternalFacadeTest {

    private static final Instant NOW = Instant.parse("2026-12-15T01:00:00.123456789Z");
    private final MemberOrderObservationQueryPort port = mock(MemberOrderObservationQueryPort.class);
    private final MemberOrderObservationInternalFacade facade = new MemberOrderObservationInternalFacade(
        new MemberOrderObservationProcessor(port, Clock.fixed(NOW, ZoneOffset.UTC)), new MemberOrderObservationInternalPresenter());

    @Test
    void presentsCodesAndCountsOnly() {
        when(port.countOrdersByStatus(7)).thenReturn(List.of(new MemberOrderStatusCountQueryResult(OrderStatus.PAID, 1)));
        when(port.countClaimsByStatus(7)).thenReturn(List.of(
            new MemberClaimStatusCountQueryResult(Claim.Type.CANCELLATION, Claim.Status.REFUND_FAILED, Claim.REFUND_BLOCKED_CODE, 2),
            new MemberClaimStatusCountQueryResult(Claim.Type.CANCELLATION, Claim.Status.REQUESTED, null, 1)));

        MemberOrderObservationInternalResponse response = facade.observe(7);

        assertThat(response.observedAt()).isEqualTo(Instant.parse("2026-12-15T01:00:00.123456Z"));
        assertThat(response.orderStatusCounts()).hasSize(OrderStatus.values().length)
            .contains(new MemberOrderObservationInternalResponse.OrderStatusCount("PAID", 1),
                new MemberOrderObservationInternalResponse.OrderStatusCount("PENDING_PAYMENT", 0));
        assertThat(response.claimStatusCounts()).containsExactly(
            new MemberOrderObservationInternalResponse.ClaimStatusCount("CANCELLATION", "REQUESTED", null, 1),
            new MemberOrderObservationInternalResponse.ClaimStatusCount("CANCELLATION", "REFUND_FAILED", "WAITING", 2));
    }

    @Test
    void dataAccessOrTransactionFailureBecomesUnavailableWithoutCause() {
        List<RuntimeException> failures = List.of(new DataAccessResourceFailureException("PRIVATE db detail"), new QueryTimeoutException("PRIVATE timeout"),
            new CannotCreateTransactionException("PRIVATE tx detail"), new TransactionTimedOutException("PRIVATE tx timeout"));
        for (RuntimeException failure : failures) {
            doThrow(failure).when(port).countClaimsByStatus(anyLong());
            assertThatThrownBy(() -> facade.observe(7)).isInstanceOfSatisfying(OrderException.class, exception -> {
                assertThat(exception.getErrorCode()).isEqualTo(OrderErrorCode.MEMBER_ORDER_OBSERVATION_UNAVAILABLE);
                assertThat(exception.getErrorCode().getCode()).isEqualTo("ORDER_071");
                assertThat(exception).hasNoCause().hasMessageNotContaining("PRIVATE");
            });
        }
    }

    @Test
    void otherFailuresAreNotDisguisedAsUnavailable() {
        doThrow(new IllegalStateException("bug")).when(port).countOrdersByStatus(anyLong());

        assertThatThrownBy(() -> facade.observe(7)).isInstanceOf(IllegalStateException.class);
    }
}
