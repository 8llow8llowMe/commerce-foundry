package com.commercefoundry.domainlayer.order.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ManualRefundReconciliationAdminItem;
import com.commercefoundry.domainlayer.order.application.info.ManualRefundReconciliationAdminInfo;
import com.commercefoundry.domainlayer.order.domain.model.ManualRefundObservationReason;
import com.commercefoundry.persistence.dto.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;

@Component
public class ManualRefundReconciliationAdminPresenter {
    public PageResponse<ManualRefundReconciliationAdminItem> toResponse(Page<ManualRefundReconciliationAdminInfo> page) {
        return PageResponse.of(page.map(row -> new ManualRefundReconciliationAdminItem(
            Long.toString(row.claimId()), Long.toString(row.paymentId()), row.orderId() == null ? null : row.orderId().toString(),
            reasonMetadata(row.reason()), row.firstObservedAt(), row.lastObservedAt())));
    }

    private CodeNameDescriptionMetadata reasonMetadata(ManualRefundObservationReason reason) {
        return switch (reason) {
            case PENDING -> new CodeNameDescriptionMetadata(reason.name(), "클레임 환불 반영 대기",
                "결제 원장에 환불이 기록됐고 클레임 확정이 지연되고 있습니다.");
            case PERMANENT_DIVERGENCE -> new CodeNameDescriptionMetadata(reason.name(), "거절한 취소에 환불 기록",
                "취소는 거절됐지만 결제 원장에 환불이 기록돼 있습니다.");
            case RESTORATION_FAILED -> new CodeNameDescriptionMetadata(reason.name(), "환불 후 재고 복원 실패",
                "클레임에 환불이 반영됐으나 재고 복원을 마치지 못했습니다.");
            case ORDER_CLEANUP_FAILED -> new CodeNameDescriptionMetadata(reason.name(), "환불 후 주문 정리 실패",
                "클레임에 환불이 반영됐으나 주문 상태 정리를 마치지 못했습니다.");
            case CORRELATION_ERROR -> new CodeNameDescriptionMetadata(reason.name(), "환불 기록 연결 확인 필요",
                "결제 원장의 기록을 주문 클레임에 연결할 수 없습니다.");
        };
    }
}
