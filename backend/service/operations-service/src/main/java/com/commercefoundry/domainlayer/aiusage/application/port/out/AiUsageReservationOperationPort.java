package com.commercefoundry.domainlayer.aiusage.application.port.out;

import com.commercefoundry.domainlayer.aiusage.domain.model.AiUsageOperationDecision;
import java.time.Instant;
import java.time.LocalDate;

public interface AiUsageReservationOperationPort {

    /** 최초 판정 소유권을 획득한다. 판정과 같은 트랜잭션에서만 호출한다. */
    boolean claim(String ownerService, String operationHash, String inputHash, Instant now);

    StoredDecision findDecision(String ownerService, String operationHash);

    void complete(String ownerService, String operationHash, StoredDecision result);

    record StoredDecision(
        String inputHash, AiUsageOperationDecision decision, Long callId, String period, LocalDate dailyBudgetDate, Long estimateMicros
    ) {
    }
}
