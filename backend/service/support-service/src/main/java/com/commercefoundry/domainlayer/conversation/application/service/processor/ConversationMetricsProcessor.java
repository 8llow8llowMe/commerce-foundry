package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import java.time.Instant;
import java.util.List;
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
    public ConversationMetricsCounts read(Instant from, Instant to, Instant asOf) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(asOf, "asOf");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("조회 시작 시각은 끝 시각보다 앞서야 합니다.");
        }

        return countInSnapshot(from, to, asOf);
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public List<AgentResponseSample> findAgentResponseSamples(Instant from, Instant to, Instant asOf, long afterReceiptId, int limit) {
        return metricsPort.findAgentResponseSamples(from, to, asOf, afterReceiptId, limit).stream()
            .map(row -> new AgentResponseSample(row.receiptId(), row.receivedAt(), row.firstAgentAt()))
            .toList();
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public List<RecontactCandidate> findRecontactCandidates(Instant from, Instant to, Instant asOf, Instant latestMatureTerminal,
                                                           long windowSeconds, long afterTerminalId, int limit) {
        return metricsPort.findRecontactCandidates(from, to, asOf, latestMatureTerminal, windowSeconds, afterTerminalId, limit).stream()
            .map(row -> new RecontactCandidate(row.terminalId(), row.guestSessionId(), row.terminalAt(), row.recontacted()))
            .toList();
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public ConversationResolutionEvidence readResolutionEvidence(Instant from, Instant to, Instant asOf) {
        return metricsPort.countResolutionEvidence(from, to, asOf);
    }

    public record AgentResponseSample(long receiptId, Instant receivedAt, Instant firstAgentAt) {
    }

    public record RecontactCandidate(long terminalId, Long guestSessionId, Instant terminalAt, boolean recontacted) {
    }

    /** 호출자의 읽기 관측 또는 일별 저장과 동일한 DB 스냅숏에서 상담 건수를 센다. */
    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public ConversationMetricsCounts countInSnapshot(Instant from, Instant to, Instant asOf) {
        var receipts = metricsPort.countReceipts(from, to, asOf);
        var terminals = metricsPort.countTerminals(from, to, asOf);
        return new ConversationMetricsCounts(receipts.receivedCount(), receipts.handoffRequestedCount(),
            terminals.resolvedCount(), terminals.closedCount(), terminals.unconfirmedAiClosureCandidateCount());
    }
}
