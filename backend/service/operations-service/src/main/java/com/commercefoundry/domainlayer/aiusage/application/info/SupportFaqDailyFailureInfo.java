package com.commercefoundry.domainlayer.aiusage.application.info;

import com.commercefoundry.domainlayer.aiusage.domain.model.SupportFaqDailyFailureObservation;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** 상담 AI 호출일별 실패 관측과 그 관측에 쓴 기간 · 예산 시간대 · 컷오프. {@code days} 는 요청 기간의 모든 날짜를 오름차순으로 담는다. */
public record SupportFaqDailyFailureInfo(LocalDate from, LocalDate to, ZoneId zone, Instant asOf, List<SupportFaqDailyFailureObservation> days) {
}
