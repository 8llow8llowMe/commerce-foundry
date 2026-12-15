package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.ClaimStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.OrderStatusCount;
import com.commercefoundry.domainlayer.order.application.info.MemberOrderObservationInfo.RefundFailure;
import com.commercefoundry.domainlayer.order.application.port.out.MemberOrderObservationQueryPort;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberClaimStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.application.port.out.query.MemberOrderStatusCountQueryResult;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 회원 범위 주문 · 클레임 상태 관측 (#884 BE-2, {@code member-withdrawal-evidence.md}). 저장된 상태별 건수라는 사실만 만든다 — 탈퇴 허가 · 거절이나
 * "탈퇴 가능" 판정을 하지 않는다. 쓰기 없음.
 */
@Component
@RequiredArgsConstructor
public class MemberOrderObservationProcessor {

    private static final Comparator<ClaimKey> CLAIM_ORDER = Comparator.<ClaimKey, Claim.Type>comparing(ClaimKey::type)
        .thenComparing(ClaimKey::status)
        .thenComparing(ClaimKey::refundFailure, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final MemberOrderObservationQueryPort queryPort;
    private final Clock clock;

    /**
     * 두 집계를 한 DB 읽기 스냅숏으로 묶는다 — REPEATABLE READ 라 두 문장이 같은 스냅숏을 본다(READ COMMITTED 면 문장마다 스냅숏이라 그 사이 전이가
     * 주문 수와 클레임 수를 어긋나게 할 수 있다). 관측 시각은 첫 문장 전에 읽어 스냅숏이 그 뒤에 잡힌다.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 2)
    public MemberOrderObservationInfo observe(long memberId) {
        // PostgreSQL timestamp 정밀도는 마이크로초다. 다른 관측 API 와 같은 기준으로 자른다.
        Instant observedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        List<OrderStatusCount> orderCounts = orderCounts(queryPort.countOrdersByStatus(memberId));
        List<ClaimStatusCount> claimCounts = claimCounts(queryPort.countClaimsByStatus(memberId));
        return new MemberOrderObservationInfo(observedAt, orderCounts, claimCounts);
    }

    /** 모든 주문 상태를 enum 순서로 0 건까지 채운다 — 응답에서 빠진 상태를 0 으로 추측하지 않게 완결된 목록으로 낸다. */
    private static List<OrderStatusCount> orderCounts(List<MemberOrderStatusCountQueryResult> rows) {
        Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
        for (MemberOrderStatusCountQueryResult row : rows) {
            counts.merge(row.status(), row.count(), Long::sum);
        }
        return Arrays.stream(OrderStatus.values()).map(status -> new OrderStatusCount(status, counts.getOrDefault(status, 0L))).toList();
    }

    /** 실패 코드를 분류로 바꾸고 같은 분류는 합친다(OTHER 는 여러 코드가 한 칸이 된다). 0 건 조합은 없다. */
    private static List<ClaimStatusCount> claimCounts(List<MemberClaimStatusCountQueryResult> rows) {
        Map<ClaimKey, Long> counts = new TreeMap<>(CLAIM_ORDER);
        for (MemberClaimStatusCountQueryResult row : rows) {
            counts.merge(new ClaimKey(row.type(), row.status(), refundFailure(row.status(), row.refundFailureCode())), row.count(), Long::sum);
        }
        return counts.entrySet().stream()
            .filter(entry -> entry.getValue() > 0)
            .map(entry -> new ClaimStatusCount(entry.getKey().type(), entry.getKey().status(), entry.getKey().refundFailure(), entry.getValue()))
            .toList();
    }

    /** REFUND_FAILED 만 분류한다. 판정은 {@link Claim#isRefundRejected()} · {@link Claim#isRefundWaiting()} 과 같은 실패 코드 상수를 쓴다. */
    private static RefundFailure refundFailure(Claim.Status status, String failureCode) {
        if (status != Claim.Status.REFUND_FAILED) {
            return null;
        }
        if (Claim.REFUND_UNCONFIRMED.equals(failureCode)) {
            return RefundFailure.UNCONFIRMED;
        }
        if (Claim.REFUND_BLOCKED_CODE.equals(failureCode)) {
            return RefundFailure.WAITING;
        }
        return RefundFailure.OTHER;
    }

    private record ClaimKey(Claim.Type type, Claim.Status status, RefundFailure refundFailure) {
    }
}
