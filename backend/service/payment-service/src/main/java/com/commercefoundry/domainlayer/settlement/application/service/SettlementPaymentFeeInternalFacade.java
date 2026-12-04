package com.commercefoundry.domainlayer.settlement.application.service;

import com.commercefoundry.domainlayer.payment.application.service.processor.PaymentLedgerProcessor;
import com.commercefoundry.domainlayer.payment.domain.model.PaymentLedgerEntry;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import com.commercefoundry.domainlayer.settlement.adapter.in.internal.presenter.SettlementPaymentFeeInternalPresenter;
import com.commercefoundry.domainlayer.settlement.application.port.in.SettlementPaymentFeeInternalUseCase;
import com.commercefoundry.domainlayer.settlement.application.service.processor.SettlementPaymentFeeProcessor;
import java.util.LinkedHashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 결제별 PG 수수료 조회 (#362, {@code payment-guide.md} §10 "결제별 수수료 조회"). 외부 I/O 가 없는 읽기라 Facade 의 읽기 전용 트랜잭션 하나로 묶는다 —
 * payment 원장(결제 · 취소)과 정산 거래 · 불일치 · 매출일을 REPEATABLE READ 한 스냅숏으로 읽는다 — 대사는 불일치와 {@code RECONCILED} 를 한 트랜잭션에서 커밋하므로,
 * 문장마다 다른 시점을 읽으면(READ COMMITTED) 불일치는 커밋 전 · 매출일은 커밋 뒤로 읽혀 틀린 확정이 나갈 수 있다. 호출자(operations)는 결과를 스냅숏으로 저장한다.
 * 다른 컨텍스트(payment)는 {@link PaymentLedgerProcessor} 로만 읽고 받은 domain 을 정산 Processor 에 넘긴다({@code architecture-guide.md} §3).
 */
@Service
@RequiredArgsConstructor
public class SettlementPaymentFeeInternalFacade implements SettlementPaymentFeeInternalUseCase {

    private final SettlementPaymentFeeProcessor feeProcessor;
    private final PaymentLedgerProcessor paymentLedgerProcessor;
    private final SettlementPaymentFeeInternalPresenter presenter;

    /** 정산 기능이 꺼져 있으면 결제 · 정산 표를 읽지 않고 "꺼짐" 을 돌려준다 — 운영에 정산 표가 아직 없을 수 있고, 수수료를 모르는 것이지 0 이 아니다. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SettlementPaymentFeeInternalResponse getPaymentFees(List<Long> paymentIds) {
        if (!feeProcessor.settlementEnabled()) {
            return presenter.toDisabledResponse();
        }
        List<PaymentLedgerEntry> ledger = paymentLedgerProcessor.findByPaymentIds(new LinkedHashSet<>(paymentIds));
        return presenter.toResponse(feeProcessor.assess(paymentIds, ledger));
    }
}
