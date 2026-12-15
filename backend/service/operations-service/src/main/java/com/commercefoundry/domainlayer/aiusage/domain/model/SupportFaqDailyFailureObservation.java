package com.commercefoundry.domainlayer.aiusage.domain.model;

import java.time.LocalDate;
import java.util.Objects;

/** 예산 시간대의 한 호출일에 대해 관측 기준으로 본 상담 호출 분류별 건수. 행이 없는 날은 모든 건수가 0이다. */
public record SupportFaqDailyFailureObservation(LocalDate calledDate, SupportFaqFailureObservation observation) {

    public SupportFaqDailyFailureObservation {
        Objects.requireNonNull(calledDate, "calledDate");
        Objects.requireNonNull(observation, "observation");
    }
}
