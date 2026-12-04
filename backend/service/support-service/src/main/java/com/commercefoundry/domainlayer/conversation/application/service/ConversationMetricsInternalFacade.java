package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationMetricsInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMetricsInternalFacade implements ConversationMetricsInternalUseCase {

    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    private final ConversationMetricsProcessor processor;
    private final ConversationMetricsInternalPresenter presenter;

    @Override
    public ConversationMetricsInternalResponse read(Instant from, Instant to, Instant asOf) {
        if (ConversationMetricsTime.outsideTimestampRange(from) || ConversationMetricsTime.outsideTimestampRange(to)
            || ConversationMetricsTime.outsideTimestampRange(asOf)
            || !from.isBefore(to) || Duration.between(from, to).compareTo(MAX_WINDOW) > 0) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_WINDOW);
        }

        Instant storedFrom = ConversationMetricsTime.ceilToMicros(from);
        Instant storedTo = ConversationMetricsTime.ceilToMicros(to);
        // 같은 저장 시각 사이의 구간에는 집계할 행이 들어올 수 없다.
        if (storedFrom.equals(storedTo)) {
            return presenter.toResponse(from, to, asOf, new ConversationMetricsCounts(0, 0, 0, 0, 0));
        }

        // Processor가 연 독립 트랜잭션의 시작·조회·커밋 실패를 같은 오류로 반환한다.
        ConversationMetricsCounts metrics;
        try {
            metrics = processor.read(storedFrom, storedTo, ConversationMetricsTime.ceilToMicros(asOf));
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support metrics read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        return presenter.toResponse(from, to, asOf, metrics);
    }
}
