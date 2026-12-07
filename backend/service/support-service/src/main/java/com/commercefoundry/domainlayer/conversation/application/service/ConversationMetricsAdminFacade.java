package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationMetricsAdminResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationMetricsAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationMetricsException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationMetricsAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAiUsageProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationDailyMetricsProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationDailyMetrics;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Slf4j
@Service
@RequiredArgsConstructor
public class ConversationMetricsAdminFacade implements ConversationMetricsAdminUseCase {
    private static final int MAX_DAYS = 31;

    private final ConversationDailyMetricsProcessor processor;
    private final ConversationAiUsageProcessor aiUsage;
    private final ConversationMetricsAdminPresenter presenter;

    @Override
    public ConversationMetricsAdminResponse readDaily(LocalDate from, LocalDate to) {
        if (from.getYear() < 1 || to.getYear() > 9999 || !from.isBefore(to) || ChronoUnit.DAYS.between(from, to) > MAX_DAYS) {
            throw new ConversationMetricsException(ConversationMetricsErrorCode.INVALID_DATE_WINDOW);
        }

        List<ConversationDailyMetrics> snapshots;
        try {
            snapshots = processor.read(from, to);
        } catch (DataAccessException | TransactionException exception) {
            log.warn("Support daily metrics read failed. causeType={}", exception.getClass().getSimpleName());
            throw new ConversationMetricsException(ConversationMetricsErrorCode.UNAVAILABLE);
        }

        return presenter.toResponse(from, to, ConversationMetricsTime.DAILY_ZONE, snapshots, aiUsage.read(snapshots));
    }
}
