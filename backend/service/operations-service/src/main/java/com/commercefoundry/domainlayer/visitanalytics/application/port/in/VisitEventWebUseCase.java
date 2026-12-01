package com.commercefoundry.domainlayer.visitanalytics.application.port.in;

import com.commercefoundry.domainlayer.visitanalytics.application.command.RecordPageViewCommand;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import java.util.UUID;

public interface VisitEventWebUseCase {

    void recordProductView(UUID eventId, long productId);

    void recordPageView(RecordPageViewCommand command);

    void recordDwell(UUID eventId, VisitPage page, long seconds);
}
