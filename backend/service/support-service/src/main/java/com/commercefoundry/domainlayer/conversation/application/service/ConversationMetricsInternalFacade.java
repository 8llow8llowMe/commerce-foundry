package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationMetricsInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationMetricsInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMetricsInternalFacade implements ConversationMetricsInternalUseCase {

    private static final Instant MIN_TIMESTAMP = Instant.parse("0001-01-01T00:00:00Z");
    private static final Instant MAX_TIMESTAMP = Instant.parse("9999-12-31T23:59:59.999999Z");
    private static final Duration MAX_WINDOW = Duration.ofDays(31);
    private static final int RATE_SCALE = 4;

    private final ConversationMetricsProcessor processor;
    private final ConversationMetricsInternalPresenter presenter;

    @Override
    public ConversationMetricsInternalResponse read(Instant from, Instant to, Instant asOf) {
        if (outsideTimestampRange(from) || outsideTimestampRange(to) || outsideTimestampRange(asOf)
            || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        Instant storedFrom = ceilToMicros(from);
        Instant storedTo = ceilToMicros(to);
        // 같은 저장 시각 사이의 구간에는 집계할 행이 들어올 수 없다.
        if (storedFrom.equals(storedTo)) {
            return presenter.toResponse(from, to, asOf, new ConversationMetricsInfo(0, 0, 0, 0, 0), null);
        }

        // Processor가 연 독립 트랜잭션의 시작·조회·커밋 실패를 같은 오류로 반환한다.
        ConversationMetricsInfo metrics;
        try {
            metrics = processor.read(storedFrom, storedTo, ceilToMicros(asOf));
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support metrics read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        BigDecimal handoffRate = metrics.receivedCount() == 0 ? null : BigDecimal.valueOf(metrics.handoffRequestedCount())
            .divide(BigDecimal.valueOf(metrics.receivedCount()), RATE_SCALE, RoundingMode.HALF_UP);
        return presenter.toResponse(from, to, asOf, metrics, handoffRate);
    }

    private static boolean outsideTimestampRange(Instant timestamp) {
        return timestamp.isBefore(MIN_TIMESTAMP) || timestamp.isAfter(MAX_TIMESTAMP);
    }

    // PostgreSQL의 저장 정밀도에서 >=와 < 조건을 보존한다. 응답에는 원래 시각을 쓴다.
    private static Instant ceilToMicros(Instant timestamp) {
        Instant truncated = timestamp.truncatedTo(ChronoUnit.MICROS);
        return timestamp.equals(truncated) ? truncated : truncated.plus(1, ChronoUnit.MICROS);
    }
}
