package com.commercefoundry.domainlayer.order.application.service;

import com.commercefoundry.domainlayer.order.application.port.in.ManualRefundReconciliationUseCase;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundCandidateProcessor;
import com.commercefoundry.domainlayer.order.application.service.processor.ManualRefundReconciliationProcessor;
import com.commercefoundry.global.properties.ManualRefundReconciliationProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class ManualRefundReconciliationFacade implements ManualRefundReconciliationUseCase {

    private final ManualRefundCandidateProcessor candidates;
    private final ManualRefundReconciliationProcessor reconciliation;
    private final ManualRefundReconciliationProperties settings;

    /** HTTP 동안 DB 트랜잭션과 잠금을 보유하지 않는다. 적용할 때 커서 세대를 다시 확인한다. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void scanOnePage() {
        var cursor = reconciliation.cursor();
        var page = candidates.readPage(cursor);
        reconciliation.apply(cursor, page, settings.grace());
    }
}
