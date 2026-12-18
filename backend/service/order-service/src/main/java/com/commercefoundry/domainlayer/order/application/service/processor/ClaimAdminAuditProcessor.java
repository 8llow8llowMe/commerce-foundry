package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.model.ClaimAdminFilter;
import com.commercefoundry.security.audit.AdminAuditLog;
import org.springframework.stereotype.Component;

/** 어드민 클레임 조회 · 수습 · 결정 감사 (#17). */
@Component
public class ClaimAdminAuditProcessor {
    public void searched(long adminId, ClaimAdminFilter filter) {
        String target = "claims?orderId=" + (filter.orderId() == null ? "ALL" : filter.orderId())
            + "&type=" + (filter.type() == null ? "ALL" : filter.type().name())
            + "&status=" + (filter.status() == null ? "ALL" : filter.status().name())
            + "&page=" + filter.page() + "&size=" + filter.size();
        AdminAuditLog.write("CLAIM_SEARCH", adminId, target, true);
    }

    public void viewed(long adminId, long claimId) {
        AdminAuditLog.write("CLAIM_VIEW", adminId, AdminAuditLog.target("claim", claimId), true);
    }

    /** 다시 시도 (#17 A2b) — 거절(409 · 503 · 404)도 false 로 남긴다. 성공은 선점이 커밋됐다는 뜻이고 환불 · 복원 결과는 상세 상태로 본다. */
    public void retried(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_RETRY", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * 수동 환불 확정 (#17 A3) — 실패도 false. 사유 원문은 감사 줄에 넣지 않는다. 사유는 클레임 결정 칸에 <b>마지막 결정만</b> 남고(뒤의 종결이 덮는다),
     * 확정이 주문 상태를 바꾼 경우(취소 완료 · 부분 취소 정리의 결제 완료 · 반품 정리)에만 주문 이력에도 남는다. 결정 누적 원장은 후속 #694 다.
     */
    public void refundConfirmed(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_REFUND_CONFIRM", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /** 복원 생략 종결 (#17 A3) — 실패도 false. */
    public void completed(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_COMPLETE", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * 반품 승인 (#17 B2c-2) — 실패(409 · 503 · 404)도 false. 성공은 승인이 커밋됐다는 뜻이고(그 직후 남긴다) 환불 · 복원 결과는 상세 상태로 본다.
     * 귀책 · 차감액 · 금액은 감사 줄에 넣지 않는다 — 클레임 승인 칸(귀책 · 재고 되돌림 · 차감액 · 승인자 · 시각)에 남는다.
     */
    public void returnApproved(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_RETURN_APPROVE", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /** 반품 거절 (#17 B2c-2) — 실패도 false. 사유 원문은 감사 줄에 넣지 않는다(클레임 결정 칸과, 주문이 바뀌었으면 주문 이력에 남는다). */
    public void returnRejected(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_RETURN_REJECT", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * 결제 후 취소 거절 (#17 A4) — 실패(409 · 503 · 404, payment 무환불 판정 거부 포함)도 false. 성공은 거절이 커밋됐다는 뜻이다. 사유 원문은 감사 줄에 넣지 않는다
     * (클레임 결정 칸과 주문 이력에 남는다). payment 판정 결과 · 사유 코드도 넣지 않는다(로그에 남는다).
     */
    public void cancellationRejected(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_CANCELLATION_REJECT", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * '환불 없음' 수동 확정 (#795) — 기능 꺼짐(503) · payment 봉인 거부 · 결과 불명(503)을 포함한 실패도 false. 성공은 거절 기록(tx2)이 커밋됐다는 뜻이다.
     * <b>메모 원문 · payment 판정 결과 · 사유 코드는 감사 줄에 넣지 않는다</b> — 메모는 클레임 결정 칸 · 주문 이력과 payment 근거 원장에 남는다. 일반 취소 거절과 행위를
     * 나눠 자동 대조 거절과 수동 확정 거절을 감사로 가른다(결정 이력 종류는 같은 {@code CANCELLATION_REJECTION} 이다). FAILURE 만으로 payment 봉인 여부를 판단할 수 없다.
     */
    public void noRefundConfirmed(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_NO_REFUND_CONFIRM", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * 주문 정리 미리보기 (#695 PR-3) — 돈 대조 금액을 보는 정산 조회라 열람을 남긴다. 실패(없는 클레임 404 등)도 false. 판정 결과(정리 방법 · 막힌 이유 · 금액)는 넣지 않는다.
     */
    public void orderSettlementViewed(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_ORDER_SETTLEMENT_VIEW", adminId, AdminAuditLog.target("claim", claimId), success);
    }

    /**
     * 주문 정리 실행 (#695 PR-3) — 실패(400 밖의 409 · 503 · 404)도 false. 성공은 정리가 커밋됐다는 뜻이고(그 직후 남긴다) 이어지는 재고 복원 결과는 상세 상태로 본다.
     * 사유 원문 · 정리 방법 · 주문 상태는 감사 줄에 넣지 않는다 — 클레임 결정 칸 · 누적 결정 이력({@code ORDER_SETTLEMENT}) · 주문 이력(바뀌었으면)에 남고 order 로그에 정리 방법이 남는다.
     */
    public void orderSettled(long adminId, long claimId, boolean success) {
        AdminAuditLog.write("CLAIM_ORDER_SETTLE", adminId, AdminAuditLog.target("claim", claimId), success);
    }
}
