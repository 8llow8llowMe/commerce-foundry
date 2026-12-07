package com.commercefoundry.domainlayer.aiusage.application.service;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageBatchResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyUsageResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.SupportFaqDailyUsagePresenter;
import com.commercefoundry.domainlayer.aiusage.application.port.in.SupportFaqDailyUsageUseCase;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqDailyUsageProcessor;
import com.commercefoundry.domainlayer.aiusage.application.command.SupportFaqDailyCostDay;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SupportFaqDailyUsageFacade implements SupportFaqDailyUsageUseCase {

    private final SupportFaqDailyUsageProcessor processor;
    private final SupportFaqDailyUsagePresenter presenter;

    @Override
    public SupportFaqDailyUsageResponse read(LocalDate from, LocalDate to, Instant asOf) {
        return presenter.toResponse(processor.read(from, to, asOf));
    }

    @Override
    public SupportFaqDailyUsageBatchResponse readByDay(List<SupportFaqDailyCostDay> days) {
        return presenter.toResponse(processor.readByDay(days));
    }
}
