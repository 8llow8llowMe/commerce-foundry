package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ClaimAdminItem;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimAdminResponse;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.response.ClaimOrderSettlementPreviewResponse;
import com.commercefoundry.domainlayer.order.application.command.ClaimNoRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimOrderSettlementCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimRefundConfirmationCommand;
import com.commercefoundry.domainlayer.order.application.command.ClaimReturnApprovalCommand;
import com.commercefoundry.domainlayer.order.application.model.ClaimAdminFilter;
import com.commercefoundry.persistence.dto.PageResponse;

public interface ClaimAdminUseCase {
    PageResponse<ClaimAdminItem> getClaims(ClaimAdminFilter filter, long adminId);
    ClaimAdminResponse getClaim(long claimId, long adminId);

    /** 결제 후 취소 클레임의 환불 · 재고 복원을 다시 시도하고 현재 상세를 돌려준다 (#17 A2b). */
    ClaimAdminResponse retry(long claimId, long expectedVersion, long adminId);

    /**
     * 환불 실패를 대표 관리자가 실제 환불을 확인한 뒤 환불 완료로 확정하고 재고 복원을 잇는다 (#17 A3) — 확정 전에 payment 에 외부 확인 환불을 먼저 기록하고
     * 기록(또는 이미 환불)일 때만 확정한다(#693). 응답에는 이번 결제 기록 결과가 실린다.
     */
    ClaimAdminResponse confirmRefund(ClaimRefundConfirmationCommand command, long adminId);

    /** 재고 복원이 종결 실패한 취소를 복원 없이 종결한다 (#17 A3). */
    ClaimAdminResponse complete(long claimId, long expectedVersion, String reason, long adminId);

    /** 검수를 마친 반품 접수를 승인하고(환불액 서버 계산 · 화면 금액 대조) 환불 · 재고 복원을 잇는다 (#17 B2c-2). */
    ClaimAdminResponse approveReturn(ClaimReturnApprovalCommand command, long adminId);

    /** 반품 접수를 거절하고 같은 커밋에서 주문을 정리한다 — 환불 · 원격 호출 없음 (#17 B2c-2). */
    ClaimAdminResponse rejectReturn(long claimId, long expectedVersion, String reason, long adminId);

    /**
     * 결제사가 종결 거절한 결제 후 취소를, payment 가 무환불을 확정한 뒤에만 거절하고 주문을 취소 요청 전 상태로 되돌린다 — 재고 복원 · 환불 없음 (#17 A4).
     */
    ClaimAdminResponse rejectCancellation(long claimId, long expectedVersion, String reason, long adminId);

    /**
     * 결제사 잔액으로 대조할 수 없는 결제(가상계좌 · 해외 통화 · 결제키 없음)의 환불 실패 취소를, 대표가 결제사 화면에서 확인한 '환불 없음'으로 payment 에 봉인한 뒤
     * 거절하고 주문을 취소 요청 전 상태로 되돌린다 — 재고 복원 · 환불 없음 (#795). 기능 플래그가 꺼져 있으면 아무것도 하지 않는다.
     */
    ClaimAdminResponse confirmNoRefundManually(ClaimNoRefundConfirmationCommand command, long adminId);

    /** 정리 불가 취소의 주문 정리 미리보기 — 잠그지 않고 아무것도 바꾸지 않는다. 대상이 아니어도 막힌 이유와 함께 답한다 (#695 PR-3). */
    ClaimOrderSettlementPreviewResponse previewOrderSettlement(long claimId, long adminId);

    /**
     * 정리 불가 취소를 운영자 사유로 정리하고(주문 · 클레임 · 결정 이력 한 커밋) 재고 복원이 이어지는 정리(클레임 REFUNDED)면 커밋 뒤 복원을 잇는다 — 새 환불은 부르지 않는다
     * (#695 PR-3).
     */
    ClaimAdminResponse settleOrder(ClaimOrderSettlementCommand command, long adminId);
}
