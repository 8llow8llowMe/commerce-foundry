package com.commercefoundry.domainlayer.aiusage.application.port.out;

import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import java.time.Instant;

public interface SupportFaqFailureObservationPort {
    /** 보존된 상담 원장을 호출 기간과 정산 컷오프로 관측한다. */
    SupportFaqFailureObservation readSupportFaqFailures(Instant from, Instant to, Instant asOf);
}
