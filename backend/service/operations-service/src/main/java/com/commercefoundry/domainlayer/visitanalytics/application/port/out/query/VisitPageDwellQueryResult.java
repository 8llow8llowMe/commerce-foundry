package com.commercefoundry.domainlayer.visitanalytics.application.port.out.query;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;

public record VisitPageDwellQueryResult(VisitPage page, long seconds, long samples) {
}
