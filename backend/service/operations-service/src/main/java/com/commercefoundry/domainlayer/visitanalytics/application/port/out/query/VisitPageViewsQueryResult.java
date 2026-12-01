package com.commercefoundry.domainlayer.visitanalytics.application.port.out.query;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;

public record VisitPageViewsQueryResult(VisitPage page, long views, long landings) {
}
