package com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageReservationResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.AiUsageSettlementResponse;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageReservation;
import com.commercefoundry.domainlayer.aiusage.application.info.AiUsageSettleResult;
import org.springframework.stereotype.Component;

/** 원장 internal 응답 (#222 A1). 예상 비용 · 확정 비용 · 누계 · 임계는 싣지 않는다 — 호출자는 호출 아이디와 반영 여부만 쓴다. */
@Component
public class AiUsageInternalPresenter {

    public AiUsageReservationResponse reservation(AiUsageReservation reservation) {
        return new AiUsageReservationResponse(Long.toString(reservation.callId()));
    }

    public AiUsageSettlementResponse settlement(AiUsageSettleResult result) {
        return new AiUsageSettlementResponse(result.applied());
    }
}
