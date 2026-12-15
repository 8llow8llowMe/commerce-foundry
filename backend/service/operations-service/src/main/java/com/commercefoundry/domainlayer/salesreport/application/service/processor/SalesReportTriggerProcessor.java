package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportErrorCode;
import com.commercefoundry.domainlayer.salesreport.application.exception.SalesReportException;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportSchedule;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 날짜를 고정한 정기 매출 리포트 작업 요청 ({@code sales-report.md} §7-6). 트리거 진입과 정기 스케줄러가 함께 쓴다.
 * 등록({@code JobSchedulePlannerProcessor.registerOnce})은 다른 컨텍스트 Processor 라 Facade 가 부른다.
 */
@Component
@RequiredArgsConstructor
public class SalesReportTriggerProcessor {

    private final SalesReportProperties properties;
    private final Clock clock;
    private final ObjectMapper mapper;

    /**
     * 기준 시각의 매장 시간대 날짜 바로 앞에 끝난 기간을 날짜 고정 payload 와 기간별 중복 방지 키로 담는다.
     *
     * @throws SalesReportException 기능이 꺼져 있으면 {@code DISABLED}, 기간이 아직 끝나지 않았으면 {@code PERIOD_NOT_FINISHED}
     */
    public JobRequest scheduledRequest(Instant referenceAt, SalesReportPeriod.Type periodType) {
        if (!properties.enabled()) {
            throw new SalesReportException(SalesReportErrorCode.DISABLED);
        }
        LocalDate referenceDate = referenceAt.atZone(properties.zone()).toLocalDate();
        SalesReportPeriod period = SalesReportPeriod.latestFinished(periodType, referenceDate);
        LocalDate today = LocalDate.now(clock.withZone(properties.zone()));
        if (!period.isFinishedBefore(today)) {
            throw new SalesReportException(SalesReportErrorCode.PERIOD_NOT_FINISHED);
        }

        var payload = mapper.createObjectNode();
        payload.put("period", period.type().name());
        payload.put("date", period.startDate().toString());
        String dedupKey = SalesReportSchedule.dedupKey(period);
        return new JobRequest(SalesReportJobProcessor.TYPE, mapper.writeValueAsString(payload), dedupKey, null, 0, null);
    }
}
