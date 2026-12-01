package com.commercefoundry.domainlayer.visitanalytics.application.command;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import java.util.UUID;

public record RecordPageViewCommand(UUID eventId, VisitPage page, boolean landing, String referrerHost, VisitUtm utm) {
}
