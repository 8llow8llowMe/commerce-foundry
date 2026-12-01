package com.commercefoundry.domainlayer.visitanalytics.application.service;

import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.port.in.VisitEventWebUseCase;
import com.commercefoundry.domainlayer.visitanalytics.application.service.processor.VisitAnalyticsProcessor;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class VisitEventWebFacade implements VisitEventWebUseCase {

    private final VisitAnalyticsProcessor processor;

    @Override
    public void recordProductView(UUID eventId, long productId) {
        processor.recordProductView(eventId, productId);
    }

    @Override
    public void recordPageView(RecordPageViewCommand command) {
        processor.recordPageView(command);
    }

    @Override
    public void recordDwell(UUID eventId, VisitPage page, long seconds) {
        processor.recordDwell(eventId, page, seconds);
    }
}
