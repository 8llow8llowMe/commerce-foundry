package com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client;

import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.SettlementReconcileClient;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.feign.dto.SettlementReconcileInternalRequest;
import com.commercefoundry.domainlayer.settlementreconcile.adapter.out.client.support.SettlementReconcileInternalResponseSupport;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.SettlementReconcileGatewayPort;
import com.commercefoundry.domainlayer.settlementreconcile.application.port.out.query.SettlementReconcileQueryResult;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** payment 정산 대사 internal 호출 어댑터. 날짜 하나를 한 번 부른다 — 재호출 · 순서는 호출 작업이 정한다. */
@Component
@RequiredArgsConstructor
public class SettlementReconcileClientAdapter implements SettlementReconcileGatewayPort {

    private final SettlementReconcileClient client;
    private final SettlementReconcileInternalResponseSupport support;

    @Override
    public SettlementReconcileQueryResult reconcile(LocalDate soldDate) {
        var request = new SettlementReconcileInternalRequest(soldDate.toString());
        return support.toQueryResult(support.call(() -> client.reconcile(request)), soldDate);
    }
}
