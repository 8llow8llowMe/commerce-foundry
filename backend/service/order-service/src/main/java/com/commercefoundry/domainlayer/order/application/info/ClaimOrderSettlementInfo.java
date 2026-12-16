package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Blocker;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import com.commercefoundry.shared.commerce.Money;
import java.util.List;
import java.util.Objects;

/**
 * 주문 정리 미리보기 (#695 PR-2, {@code order-flow-guide.md} §5 "주문 정리") — 실행({@code ClaimOrderSettlementProcessor#settle})과 같은 판정
 * ({@link ClaimOrderSettlementPolicy#plan})을 잠금 없이 한 결과다. 실행이 다시 판정하므로 화면 표시용이다.
 *
 * <p>막힌 이유가 설정(기능 꺼짐 {@link Blocker#FEATURE_OFF} · 자동 처리 꺼짐 {@link Blocker#AUTO_PROCESSING_OFF})이면 정리 방법 · 다음 상태 · 안내는 참고용으로 그대로 싣는다.
 * 데이터 이유로 막혔으면 정리 방법이 없다.
 *
 * @param version 실행 요청의 {@code expectedVersion} 으로 그대로 보내는 클레임 버전
 * @param action 서버가 판정한 정리 방법 — 실행 요청의 {@code expectedAction} 으로 그대로 보낸다. 데이터 이유로 막혔으면 null
 * @param blocker 지금 정리할 수 없는 이유. 정리할 수 있으면 null
 * @param orderStatus 지금 주문 상태. 주문이 없으면(데이터 이상) null
 * @param nextOrderStatus 정리 뒤 주문 상태. 정리 방법이 없으면 null
 * @param restoresStock 정리 뒤 재고 복원이 이어지는가(클레임 REFUNDED). 출고 뒤 종결 · 정리 방법 없음이면 false
 * @param refundCheck 돈 대조 — 막혔어도 계산할 수 있는 만큼 싣는다
 */
public record ClaimOrderSettlementInfo(
    long claimId, long orderId, long version, Action action, Blocker blocker, OrderStatus orderStatus, OrderStatus nextOrderStatus,
    boolean restoresStock, RefundCheck refundCheck, List<Notice> notices
) {

    public ClaimOrderSettlementInfo {
        Objects.requireNonNull(refundCheck, "refundCheck");
        notices = List.copyOf(notices);
    }

    /**
     * 판정 결과를 옮긴다. {@code configurationBlocker} 가 있으면 판정이 통과했어도 그 이유로 막는다 — 데이터 이유가 있으면 데이터 이유가 먼저다
     * ({@link Blocker#FEATURE_OFF} 는 예외로 늘 먼저 보인다 — 실행이 데이터를 읽기 전에 503 으로 막는 것과 같다).
     */
    public static ClaimOrderSettlementInfo of(Claim claim, OrderStatus orderStatus, ClaimOrderSettlementPolicy.Plan plan, Blocker configurationBlocker) {
        Blocker blocker = plan.blocker();
        if (configurationBlocker == Blocker.FEATURE_OFF || (blocker == null && configurationBlocker != null)) {
            blocker = configurationBlocker;
        }
        ClaimOrderSettlementPolicy.RefundCheck check = plan.refundCheck();
        return new ClaimOrderSettlementInfo(claim.id(), claim.orderId(), Objects.requireNonNull(claim.version(), "version"), plan.action(), blocker,
            orderStatus, plan.nextOrderStatus(), plan.restoresStock(),
            new RefundCheck(check.paid(), check.settledRefund(), check.expectedSettledRefund(), check.matched()), plan.notices());
    }

    /** 주문이 없는 클레임(데이터 이상) — 판정할 수 없다. 정리 대상이 아니면 대상 아님이 먼저다. */
    public static ClaimOrderSettlementInfo orderMissing(Claim claim, Blocker configurationBlocker) {
        Blocker blocker = configurationBlocker == Blocker.FEATURE_OFF ? Blocker.FEATURE_OFF
            : claim.isUnsettledCancellation() ? Blocker.ORDER_NOT_SETTLEABLE : Blocker.NOT_TARGET;
        return new ClaimOrderSettlementInfo(claim.id(), claim.orderId(), Objects.requireNonNull(claim.version(), "version"), null, blocker, null, null,
            false, new RefundCheck(null, null, null, false), List.of());
    }

    /** 지금 정리할 수 있는가 — 막힌 이유가 없다. */
    public boolean settleable() {
        return blocker == null;
    }

    /**
     * 돈 대조 ({@link ClaimOrderSettlementPolicy.RefundCheck}).
     *
     * @param paid 결제 총액. 결제 완료 기록이 없으면 null
     * @param settledRefund 환불이 기록된 취소의 환불 예정액 합. 셀 수 없으면 null
     * @param expectedSettledRefund 주문서 총액 − 남은 수량 금액. 셀 수 없으면 null
     * @param matched 네 검사(결제 기록 · 통화 · 총액 · 합계)가 모두 맞는가
     */
    public record RefundCheck(Money paid, Money settledRefund, Money expectedSettledRefund, boolean matched) {
    }
}
