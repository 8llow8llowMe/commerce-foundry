package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor.AgentResponseSample;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationAgentFirstResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationAgentFirstResponseFacade {
    private static final Duration MAX_WINDOW = Duration.ofDays(31);
    private static final int BATCH_SIZE = 500;

    private final ConversationMetricsProcessor metricsProcessor;

    /** 접수와 답변의 저장 시각을 같은 읽기 스냅숏에서 관측한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public ConversationAgentFirstResponse read(Instant from, Instant to, Instant asOf) {
        if (from == null || to == null || asOf == null
            || ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf) || !from.isBefore(to)
            || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        return observe(ConversationMetricsTime.ceilToMicros(from), ConversationMetricsTime.ceilToMicros(to),
            ConversationMetricsTime.ceilToMicros(asOf));
    }

    /** 서울 기준일의 기존 상담 건수와 첫 상담원 응답을 하나의 읽기 스냅숏에서 집계한다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public DailyObservation readDaily(LocalDate metricDate, Instant asOf) {
        if (metricDate == null || metricDate.getYear() < 1 || metricDate.getYear() > 9999) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_DATE_WINDOW);
        }
        if (asOf == null || ConversationMetricsTime.outsideTimestampRange(asOf)) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }
        Instant from = metricDate.atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        Instant to = metricDate.plusDays(1).atStartOfDay(ConversationMetricsTime.DAILY_ZONE).toInstant();
        Instant cutoff = ConversationMetricsTime.ceilToMicros(asOf);
        var counts = metricsProcessor.countInSnapshot(from, to, cutoff);
        return new DailyObservation(metricDate, cutoff, counts, observe(from, to, cutoff));
    }

    private ConversationAgentFirstResponse observe(Instant storedFrom, Instant storedTo, Instant storedAsOf) {
        if (!storedFrom.isBefore(storedTo) || !storedFrom.isBefore(storedAsOf)) {
            return new ConversationAgentFirstResponse(0, 0, 0, BigInteger.ZERO);
        }

        long measuredCount = 0;
        long unansweredCount = 0;
        long inconsistentTimestampCount = 0;
        BigInteger totalResponseMicros = BigInteger.ZERO;
        long afterReceiptId = 0;
        List<AgentResponseSample> batch;
        do {
            batch = metricsProcessor.findAgentResponseSamples(storedFrom, storedTo, storedAsOf, afterReceiptId, BATCH_SIZE);
            for (AgentResponseSample sample : batch) {
                if (sample.firstAgentAt() == null) {
                    unansweredCount++;
                } else if (sample.firstAgentAt().isBefore(sample.receivedAt())) {
                    inconsistentTimestampCount++;
                } else {
                    measuredCount++;
                    totalResponseMicros = totalResponseMicros.add(
                        BigInteger.valueOf(ChronoUnit.MICROS.between(sample.receivedAt(), sample.firstAgentAt())));
                }
            }
            if (batch.size() == BATCH_SIZE) {
                afterReceiptId = batch.getLast().receiptId();
            }
        } while (batch.size() == BATCH_SIZE);

        return new ConversationAgentFirstResponse(measuredCount, unansweredCount, inconsistentTimestampCount, totalResponseMicros);
    }

    public record DailyObservation(LocalDate metricDate, Instant asOf, ConversationMetricsCounts counts,
                                   ConversationAgentFirstResponse firstResponse) {
    }
}
