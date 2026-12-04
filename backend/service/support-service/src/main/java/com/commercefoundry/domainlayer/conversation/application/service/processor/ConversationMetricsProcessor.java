package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationMetricsInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import java.time.Instant;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationMetricsProcessor {
    private final ConversationMetricsReadPort metricsPort;

    /** 두 집계가 같은 DB 스냅숏을 읽는다. 관측 사실의 기준 시각은 호출자가 고정한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationMetricsInfo read(Instant from, Instant to, Instant asOf) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(asOf, "asOf");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("조회 시작 시각은 끝 시각보다 앞서야 합니다.");
        }

        var receipts = metricsPort.countReceipts(from, to, asOf);
        var terminals = metricsPort.countTerminals(from, to, asOf);
        return new ConversationMetricsInfo(receipts.receivedCount(), receipts.handoffRequestedCount(),
            terminals.resolvedCount(), terminals.closedCount(), terminals.unconfirmedAiClosureCandidateCount());
    }
}
