package com.commercefoundry.domainlayer.salesreport.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportSchedulerUseCase;
import com.commercefoundry.domainlayer.salesreport.application.port.in.SalesReportTriggerUseCase.Registration;
import com.commercefoundry.domainlayer.salesreport.application.service.processor.SalesReportTriggerProcessor;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import com.commercefoundry.global.properties.SalesReportScheduleProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 단위마다 기준 날짜를 정해 날짜 고정 작업을 등록한다. 기준 날짜는 매장 시간대 현재 시각이 그 단위의 시각 이상이면 오늘, 아니면 어제다 —
 * 시각이 지나기 전에는 하나 앞 기간(이미 등록된 기간)을 다시 보고 중복 방지 키가 막는다. 그래서 늦게 기동해도 시각이 지난 가장 최근 완료 기간 하나만 등록된다.
 * 요청 구성은 트리거 진입({@code SalesReportTriggerFacade})과 같은 {@link SalesReportTriggerProcessor} 를 쓴다 — 기간 · payload · 중복 방지 키가 같다.
 * 등록은 planner 락 안에서 커밋돼야 해 트랜잭션을 걸지 않는다({@link JobSchedulePlannerProcessor#registerOnce}).
 */
@Service
@RequiredArgsConstructor
public class SalesReportSchedulerFacade implements SalesReportSchedulerUseCase {

    private final SalesReportTriggerProcessor trigger;
    private final JobSchedulePlannerProcessor jobPlanner;
    private final SalesReportProperties salesReport;
    private final SalesReportScheduleProperties schedule;
    private final Clock clock;

    @Override
    public List<Outcome> registerDue() {
        ZoneId zone = salesReport.zone();
        LocalDateTime now = LocalDateTime.now(clock.withZone(zone));
        List<Outcome> outcomes = new ArrayList<>(SalesReportPeriod.Type.values().length);
        for (SalesReportPeriod.Type type : SalesReportPeriod.Type.values()) {
            LocalDate referenceDate = now.toLocalTime().isBefore(notBefore(type)) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
            Instant referenceAt = referenceDate.atStartOfDay(zone).toInstant();
            SalesReportPeriod period = SalesReportPeriod.latestFinished(type, referenceDate);
            try {
                Registration registration = jobPlanner.registerOnce(trigger.scheduledRequest(referenceAt, type))
                    .map(created -> created ? Registration.REGISTERED : Registration.ALREADY_REGISTERED)
                    .orElse(Registration.BUSY);
                outcomes.add(Outcome.of(period, registration));
            } catch (RuntimeException exception) {
                outcomes.add(Outcome.failed(period, exception));
            }
        }
        return outcomes;
    }

    private LocalTime notBefore(SalesReportPeriod.Type type) {
        return switch (type) {
            case DAILY -> schedule.dailyAt();
            case WEEKLY -> schedule.weeklyAt();
            case MONTHLY -> schedule.monthlyAt();
        };
    }
}
