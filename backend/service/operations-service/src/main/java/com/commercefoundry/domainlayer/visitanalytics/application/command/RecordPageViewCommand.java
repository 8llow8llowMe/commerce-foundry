package com.commercefoundry.domainlayer.visitanalytics.application.command;

import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitCountry;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitPage;
import com.commercefoundry.domainlayer.visitanalytics.application.model.VisitUtm;
import java.util.UUID;

/** {@code country} 가 null 이면 국가를 세지 않는다(국가 수집 OFF). 미확인은 {@link VisitCountry#unknown()} 이다. */
public record RecordPageViewCommand(UUID eventId, VisitPage page, boolean landing, String referrerHost, VisitUtm utm, VisitCountry country) {
}
