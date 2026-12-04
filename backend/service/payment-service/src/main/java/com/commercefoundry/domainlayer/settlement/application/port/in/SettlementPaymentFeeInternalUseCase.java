package com.commercefoundry.domainlayer.settlement.application.port.in;

import com.commercefoundry.domainlayer.settlement.adapter.in.internal.dto.response.SettlementPaymentFeeInternalResponse;
import java.util.List;

/** 결제별 PG 수수료와 확정 여부 — operations 공헌이익 리포트(#362)가 결제 아이디 묶음(1~100개)으로 부른다. */
public interface SettlementPaymentFeeInternalUseCase {

    SettlementPaymentFeeInternalResponse getPaymentFees(List<Long> paymentIds);
}
