package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.item.ManualRefundReconciliationAdminItem;
import com.commercefoundry.persistence.dto.PageResponse;

public interface ManualRefundReconciliationAdminUseCase {
    PageResponse<ManualRefundReconciliationAdminItem> list(int page, int size, long adminId);
}
