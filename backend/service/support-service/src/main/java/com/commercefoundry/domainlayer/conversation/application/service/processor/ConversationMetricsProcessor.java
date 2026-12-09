package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationMetricsReadPort.ResponseSample;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationFirstResponseTiming;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationResolutionEvidence;
import java.math.BigInteger;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
    private static final int RESPONSE_BATCH_SIZE = 500;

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
    public ConversationFirstResponseTiming observeAgentResponseInSnapshot(Instant from, Instant to, Instant asOf) {
        return observeResponseInSnapshot(from, to, asOf, metricsPort::findAgentResponseSamples);
    }

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public ConversationFirstResponseTiming observeAiResponseInSnapshot(Instant from, Instant to, Instant asOf) {
        return observeResponseInSnapshot(from, to, asOf, metricsPort::findAiResponseSamples);
    }

    private static ConversationFirstResponseTiming observeResponseInSnapshot(Instant from, Instant to, Instant asOf, ResponseSamples source) {
        if (!from.isBefore(to) || !from.isBefore(asOf)) {
            return new ConversationFirstResponseTiming(0, 0, 0, BigInteger.ZERO);
        }

        long measuredCount = 0;
        long unansweredCount = 0;
        long inconsistentTimestampCount = 0;
        BigInteger totalResponseMicros = BigInteger.ZERO;
        long afterReceiptId = 0;
        List<ResponseSample> batch;
        do {
            batch = source.find(from, to, asOf, afterReceiptId, RESPONSE_BATCH_SIZE);
            for (ResponseSample sample : batch) {
                if (sample.replyAt() == null) {
                    unansweredCount++;
                } else if (sample.replyAt().isBefore(sample.receivedAt())) {
                    inconsistentTimestampCount++;
                } else {
                    measuredCount++;
                    totalResponseMicros = totalResponseMicros.add(
                        BigInteger.valueOf(ChronoUnit.MICROS.between(sample.receivedAt(), sample.replyAt())));
                }
            }
            if (batch.size() == RESPONSE_BATCH_SIZE) {
                afterReceiptId = batch.getLast().receiptId();
            }
        } while (batch.size() == RESPONSE_BATCH_SIZE);

        return new ConversationFirstResponseTiming(measuredCount, unansweredCount, inconsistentTimestampCount, totalResponseMicros);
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

    private interface ResponseSamples {
        List<ResponseSample> find(Instant from, Instant to, Instant asOf, long afterReceiptId, int limit);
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
