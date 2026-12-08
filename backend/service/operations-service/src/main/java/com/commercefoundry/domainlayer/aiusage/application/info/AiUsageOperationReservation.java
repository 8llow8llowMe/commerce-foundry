package com.commercefoundry.domainlayer.aiusage.application.info;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import java.time.LocalDate;

/** 작업 키의 최초 판정과 이번 요청의 전송 가능 여부. 재생 응답은 읽기 전용 영수증이다. */
public record AiUsageOperationReservation(
    AiUsageOperationDecision decision, boolean replay, AiUsageReservation reservation, LocalDate dailyBudgetDate
) {

    public boolean permitsDispatch() {
        return decision == AiUsageOperationDecision.APPROVED && !replay;
    }
}
