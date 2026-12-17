package com.commercefoundry.domainlayer.order.application.info;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.order.domain.model.Claim;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Action;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.RefundCheck;
import com.commercefoundry.domainlayer.order.domain.model.OrderStatus;
import java.util.List;
import java.util.Objects;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 주문 정리 미리보기 (#695 PR-2 · PR-4 취소 · 반품, {@code order-flow-guide.md} §5 "주문 정리") — 실행({@code ClaimOrderSettlementProcessor#settle})과 같은 판정
 * ({@link ClaimOrderSettlementPolicy#plan})을 잠금 없이 한 결과다. 실행이 다시 판정하므로 화면 표시용이다. 최종 막힘 이유({@link Blocker})는 부르는 쪽
 * (Processor) 한 곳이 정해 넘긴다 — 이 레코드는 옮기기만 한다.
 *
 * <p>막힌 이유가 설정(기능 꺼짐 · 자동 처리 꺼짐)이고 판정은 통과했으면 정리 방법 · 다음 상태 · 안내는 참고용으로 그대로 싣는다. 데이터 이유로 막혔으면 정리 방법이 없다.
 *
 * @param version 실행 요청의 {@code expectedVersion} 으로 그대로 보내는 클레임 버전
 * @param action 서버가 판정한 정리 방법 — 실행 요청의 {@code expectedAction} 으로 그대로 보낸다. 데이터 이유로 막혔으면 null
 * @param blocker 지금 정리할 수 없는 최종 이유. 정리할 수 있으면 null
 * @param orderStatus 지금 주문 상태 — 실행 요청의 {@code expectedOrderStatus} 로 그대로 보낸다. 주문이 없으면(데이터 이상) null
 * @param nextOrderStatus 정리 뒤 주문 상태. 정리 방법이 없으면 null
 * @param restoresStock 정리 뒤 재고 복원이 이어지는가(클레임 REFUNDED). 출고 뒤 종결 · 재고로 되돌리지 않는 반품 · 정리 방법 없음이면 false
 * @param refundCheck 돈 대조(도메인 값 그대로) — 막혔어도 계산할 수 있는 만큼 싣는다
 */
public record ClaimOrderSettlementPreviewInfo(
    long claimId, long orderId, long version, Action action, Blocker blocker, OrderStatus orderStatus, OrderStatus nextOrderStatus,
    boolean restoresStock, RefundCheck refundCheck, List<Notice> notices
) {
    private static final RefundCheck NOT_CHECKED = new RefundCheck(null, null, null, false);

    public ClaimOrderSettlementPreviewInfo {
        Objects.requireNonNull(refundCheck, "refundCheck");
        notices = List.copyOf(notices);
    }

    /** 판정 결과와 최종 막힘 이유를 옮긴다. */
    public static ClaimOrderSettlementPreviewInfo of(Claim claim, OrderStatus orderStatus, ClaimOrderSettlementPolicy.Plan plan, Blocker blocker) {
        return new ClaimOrderSettlementPreviewInfo(claim.id(), claim.orderId(), Objects.requireNonNull(claim.version(), "version"), plan.action(), blocker,
            orderStatus, plan.nextOrderStatus(), plan.restoresStock(), plan.refundCheck(), plan.notices());
    }

    /** 주문이 없는 클레임(데이터 이상) — 판정하지 못했다. 막힘 이유는 부르는 쪽이 정한다. */
    public static ClaimOrderSettlementPreviewInfo orderMissing(Claim claim, Blocker blocker) {
        return new ClaimOrderSettlementPreviewInfo(claim.id(), claim.orderId(), Objects.requireNonNull(claim.version(), "version"), null,
            Objects.requireNonNull(blocker, "blocker"), null, null, false, NOT_CHECKED, List.of());
    }

    /** 지금 정리할 수 있는가 — 막힌 이유가 없다. */
    public boolean settleable() {
        return blocker == null;
    }

    /**
     * 미리보기의 최종 막힘 이유 — 이름(코드)이 API 값이다. 데이터 이유 넷({@link ClaimOrderSettlementPolicy.Blocker})에 설정 이유 둘을 더한다. 실행 API 의
     * 오류 코드와 짝을 이룬다 — {@link #FEATURE_OFF} 503 {@code ORDER_077}, {@link #AUTO_PROCESSING_OFF} 503 {@code ORDER_040}, 나머지는
     * {@link ClaimOrderSettlementPolicy.Blocker} 와 같다.
     */
    @Getter
    @RequiredArgsConstructor
    public enum Blocker implements CodeNameDescribable {
        FEATURE_OFF("주문 정리 기능 꺼짐", "주문 정리 기능이 아직 켜지지 않았습니다. 시스템 관리자에게 확인해 주세요."),
        NOT_TARGET(ClaimOrderSettlementPolicy.Blocker.NOT_TARGET),
        ORDER_NOT_SETTLEABLE(ClaimOrderSettlementPolicy.Blocker.ORDER_NOT_SETTLEABLE),
        OTHER_CANCELLATION_OPEN(ClaimOrderSettlementPolicy.Blocker.OTHER_CANCELLATION_OPEN),
        REFUND_TOTAL_MISMATCH(ClaimOrderSettlementPolicy.Blocker.REFUND_TOTAL_MISMATCH),
        AUTO_PROCESSING_OFF("자동 처리 꺼짐", "재고 복원을 이어 갈 자동 처리가 꺼져 있어 지금은 정리할 수 없습니다. 시스템 관리자에게 확인해 주세요.");

        private final String displayName;
        private final String description;

        Blocker(ClaimOrderSettlementPolicy.Blocker data) {
            this(data.getDisplayName(), data.getDescription());
        }

        /** 데이터 이유를 같은 이름의 값으로 옮긴다. */
        public static Blocker of(ClaimOrderSettlementPolicy.Blocker data) {
            return switch (data) {
                case NOT_TARGET -> NOT_TARGET;
                case ORDER_NOT_SETTLEABLE -> ORDER_NOT_SETTLEABLE;
                case OTHER_CANCELLATION_OPEN -> OTHER_CANCELLATION_OPEN;
                case REFUND_TOTAL_MISMATCH -> REFUND_TOTAL_MISMATCH;
            };
        }
    }
}
