package com.commercefoundry.domainlayer.aiusage.application.port.out;

import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqFailureObservation;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface SupportFaqFailureObservationPort {
    /** 보존된 상담 원장을 호출 기간과 정산 컷오프로 관측한다. */
    SupportFaqFailureObservation readSupportFaqFailures(Instant from, Instant to, Instant asOf);

    /** 같은 분류를 예산 시간대의 호출일 {@code [from, to)} 마다 나눠, 행이 없는 날까지 모든 날짜를 오름차순으로 돌려준다. */
    List<SupportFaqDailyFailureObservation> readSupportFaqDailyFailures(LocalDate from, LocalDate to, Instant asOf);
}
