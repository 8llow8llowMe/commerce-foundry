package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.application.command.OrderContributionObservationQuery.Reference;
import com.commercefoundry.domainlayer.order.application.info.OrderContributionSourceInfo.OrderRow;
import com.commercefoundry.domainlayer.order.domain.model.OrderPayment;
import com.commercefoundry.shared.commerce.CurrencyCode;
import java.time.Instant;
import java.util.List;

/** 한 주문 DB 스냅숏에서 조립한 관측. 시작 시각은 커밋 경계 또는 재조회 토큰으로 쓰지 않는다. */
public record OrderContributionObservation(
    Instant from, Instant to, CurrencyCode currency, Instant readStartedAt, List<OrderRow> paidOrders, List<Decision> expectedDecisions
) {

    public OrderContributionObservation {
        paidOrders = List.copyOf(paidOrders);
        expectedDecisions = List.copyOf(expectedDecisions);
    }

    /**
     * 정확히 대조된 결제만 최초 판정과 그 기록의 선점 복원 자료를 갖는다.
     * 복원 클레임이 없는 경우에도 다른 경로의 복원 완료 여부는 이 자료로 알 수 없다.
     */
    public record Decision(Reference reference, Status status, Long orderPaymentId, OrderPayment.Result recordedResult,
                           boolean reservationRestorationClaimRecorded, Instant reservationRestoredAt) {
    }

    public enum Status {
        APPLIED, REJECTION_RECORDED, REFERENCE_MISMATCH, UNOBSERVED
    }
}
