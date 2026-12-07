package com.commercefoundry.domainlayer.aiusage.application.port.out;

import java.time.Instant;
import java.time.LocalDate;

/** 월 예약·정산과 같은 트랜잭션에서 사용하는 서울 일자·기능별 카운터. 금액 단위는 micro-USD다. */
public interface AiUsageDayRepositoryPort {

    boolean reserve(LocalDate budgetDate, String feature, long estimateMicros, long limitMicros, Instant now);

    void settle(LocalDate budgetDate, String feature, long estimateMicros, long actualMicros, Instant now);
}
