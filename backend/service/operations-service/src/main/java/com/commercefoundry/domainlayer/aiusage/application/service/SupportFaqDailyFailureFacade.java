package com.commercefoundry.domainlayer.aiusage.application.service;

import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.dto.response.SupportFaqDailyFailureResponse;
import com.commercefoundry.domainlayer.aiusage.adapter.in.internal.presenter.SupportFaqDailyFailurePresenter;
import com.commercefoundry.domainlayer.aiusage.application.port.in.SupportFaqDailyFailureUseCase;
import com.commercefoundry.domainlayer.aiusage.application.service.processor.SupportFaqFailureObservationProcessor;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class SupportFaqDailyFailureFacade implements SupportFaqDailyFailureUseCase {

    private final SupportFaqFailureObservationProcessor processor;
    private final SupportFaqDailyFailurePresenter presenter;

    /** 원장 읽기 트랜잭션은 저장소 어댑터가 연다 — 기간 검증 · 원장 장애 번역은 Processor 가 한다. */
    @Override
    public SupportFaqDailyFailureResponse read(LocalDate from, LocalDate to, Instant asOf) {
        return presenter.toResponse(processor.readDailyWindow(from, to, asOf));
    }
}
