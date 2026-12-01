package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.info.ManualRefundReconciliationAdminInfo;
import com.commercefoundry.domainlayer.order.application.port.out.ManualRefundReconciliationAdminQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ManualRefundReconciliationAdminProcessor {
    private final ManualRefundReconciliationAdminQueryPort queryPort;

    @Transactional(readOnly = true, timeout = 3)
    public Page<ManualRefundReconciliationAdminInfo> list(int page, int size) {
        return queryPort.findVisible(page, size)
            .map(row -> new ManualRefundReconciliationAdminInfo(row.claimId(), row.paymentId(), row.orderId(), row.reason(),
                row.firstObservedAt(), row.lastObservedAt()));
    }
}
