package com.commercefoundry.domainlayer.order.adapter.in.admin.presenter;

import com.commercefoundry.commerce.support.web.MoneyItems;
import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminLineItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminRecoveryItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminRefundConfirmationItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminReturnApprovalItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminReturnDecisionItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimAdminResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.application.info.ClaimAdminSummaryInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimAdminDetailInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimOrderSettlementPreviewInfo;
import com.commercefoundry.domainlayer.order.application.info.ClaimRefundConfirmationInfo;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.Notice;
import com.commercefoundry.domainlayer.order.domain.model.ClaimOrderSettlementPolicy.RefundCheck;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class ClaimAdminPresenter {
    public PageResponse<ClaimAdminItem> toPageResponse(Page<ClaimAdminSummaryInfo> page) {
        return PageResponse.of(page.map(row -> new ClaimAdminItem(String.valueOf(row.claimId()), String.valueOf(row.orderId()),
            row.type().toMetadata(), row.status().toMetadata(), MoneyItems.of(row.expectedRefund()), row.requestedAt())));
    }

    /** 상세 조회 · 수동 환불 확정 밖의 동작 응답 — {@code refundConfirmation} 은 null 이다. */
    public ClaimAdminResponse toResponse(ClaimAdminDetailInfo claim) {
        return toResponse(claim, null);
    }

    /** 수동 환불 확정 응답 (#693) — 다시 읽은 상세에 이번 동작의 결제 기록 결과를 싣는다. {@code refundConfirmation} 이 null 이면 상세 조회와 같다. */
    public ClaimAdminResponse toResponse(ClaimAdminDetailInfo claim, ClaimRefundConfirmationInfo refundConfirmation) {
        ClaimAdminDetailInfo.Recovery recovery = claim.recovery();
        ClaimAdminDetailInfo.LastDecision decision = recovery.lastDecision();
        return new ClaimAdminResponse(String.valueOf(claim.claimId()), String.valueOf(claim.orderId()), claim.type().toMetadata(), claim.status().toMetadata(),
            MoneyItems.of(claim.expectedRefund()), claim.requestedAt(), claim.items().stream()
                .map(item -> new ClaimAdminLineItem(String.valueOf(item.orderItemId()), item.quantity(), item.reason().toMetadata())).toList(),
            new ClaimAdminRecoveryItem(recovery.situation().toMetadata(), recovery.nextAutomaticAttemptAt(), recovery.retryable(), recovery.refundConfirmable(),
                recovery.completable(), recovery.cancellationRejectable(),
                decision == null ? null : new ClaimAdminRecoveryItem.DecisionItem(decision.reason(), decision.decidedAt()), recovery.version()),
            toApprovalItem(claim.returnApproval()), toDecisionItem(claim.returnDecision()), toRefundConfirmationItem(refundConfirmation),
            claim.decisionHistory().stream()
                .map(entry -> new ClaimAdminResponse.DecisionHistoryItem(entry.kind().name(), entry.reason(), entry.decidedAt())).toList());
    }

    /**
     * 주문 정리 미리보기 (#695 PR-3) — 정리 방법 · 막힌 이유 · 주문 상태는 metadata(없으면 null), 돈 대조 금액은 null 을 그대로 둔다(0원으로 바꾸지 않는다).
     * 버전은 상세의 {@code recovery.version} 과 같은 long 이다.
     */
    public ClaimOrderSettlementPreviewResponse toOrderSettlementPreviewResponse(ClaimOrderSettlementPreviewInfo preview) {
        RefundCheck check = preview.refundCheck();
        return new ClaimOrderSettlementPreviewResponse(String.valueOf(preview.claimId()), String.valueOf(preview.orderId()), preview.version(),
            preview.action() == null ? null : preview.action().toMetadata(), preview.blocker() == null ? null : preview.blocker().toMetadata(),
            preview.settleable(), preview.orderStatus() == null ? null : preview.orderStatus().toMetadata(),
            preview.nextOrderStatus() == null ? null : preview.nextOrderStatus().toMetadata(), preview.restoresStock(),
            new ClaimOrderSettlementPreviewResponse.RefundCheckItem(MoneyItems.of(check.paid()), MoneyItems.of(check.settledRefund()),
                MoneyItems.of(check.returnDeduction()), MoneyItems.of(check.expectedSettledRefund()), check.matched()),
            preview.notices().stream().map(Notice::toMetadata).toList());
    }

    private static ClaimAdminRefundConfirmationItem toRefundConfirmationItem(ClaimRefundConfirmationInfo confirmation) {
        if (confirmation == null) {
            return null;
        }
        return new ClaimAdminRefundConfirmationItem(confirmation.outcome().toMetadata(),
            confirmation.channel() == null ? null : confirmation.channel().toMetadata(), confirmation.pgReconciled());
    }

    private static ClaimAdminReturnApprovalItem toApprovalItem(ClaimAdminDetailInfo.ReturnApproval approval) {
        if (approval == null) {
            return null;
        }
        return new ClaimAdminReturnApprovalItem(approval.fault().toMetadata(), approval.restock(), MoneyItems.of(approval.deduction()), approval.approvedAt());
    }

    /** 정책 금액은 0 이하일 수 있어 Money 가 아니다 — 최소 단위 정수 + 통화 코드로 그대로 옮긴다. */
    private static ClaimAdminReturnDecisionItem toDecisionItem(ClaimAdminDetailInfo.ReturnDecision preview) {
        if (preview == null) {
            return null;
        }
        return new ClaimAdminReturnDecisionItem(preview.approvable(), preview.rejectable(), preview.blocker() == null ? null : preview.blocker().toMetadata(),
            preview.defaultFault() == null ? null : preview.defaultFault().toMetadata(),
            preview.refundByFault().stream().map(refund -> new ClaimAdminReturnDecisionItem.RefundItem(refund.fault().toMetadata(),
                MoneyItem.of(refund.policyAmount(), refund.currency().name()))).toList());
    }
}
