package com.commercefoundry.domainlayer.conversation.application.port.out;

import java.time.Instant;

public interface ConversationMetricsReadPort {
    /** 최초 고객 메시지의 저장 시각이 [from, to)인 접수 및 이관 집계. asOf는 제외한다. */
    ReceiptQueryResult countReceipts(Instant from, Instant to, Instant asOf);

    /** 최초 종료 전이 시각이 [from, to)인 대화 집계. asOf는 제외한다. */
    TerminalQueryResult countTerminals(Instant from, Instant to, Instant asOf);

    record ReceiptQueryResult(long receivedCount, long handoffRequestedCount) {
    }

    record TerminalQueryResult(long resolvedCount, long closedCount, long unconfirmedAiClosureCandidateCount) {
    }
}
