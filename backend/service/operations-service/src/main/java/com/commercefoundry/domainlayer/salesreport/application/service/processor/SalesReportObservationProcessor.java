package com.commercefoundry.domainlayer.salesreport.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobStatus;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemObservation;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportObservationInfo;
import com.commercefoundry.domainlayer.salesreport.application.info.SalesReportObservationInfo.Status;
import com.commercefoundry.domainlayer.salesreport.application.model.SalesReportRemoteFailure;
import com.commercefoundry.domainlayer.salesreport.application.port.out.SalesReportObservationRepositoryPort;
import com.commercefoundry.domainlayer.salesreport.domain.model.SalesReportPeriod;
import com.commercefoundry.global.properties.SalesReportProperties;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class SalesReportObservationProcessor {

    private static final Pattern DATE_FORMAT = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final String FAILURE_DATE_PREFIX = "salesDate=";

    private final SalesReportObservationRepositoryPort repository;
    private final ObjectMapper mapper;

    @Transactional(readOnly = true, propagation = Propagation.MANDATORY)
    public Optional<SalesReportObservationInfo> findScheduledSnapshot(SalesReportPeriod period) {
        return repository.findLatestScheduledSnapshot(period)
            .map(saved -> new SalesReportObservationInfo(period, Status.GENERATED, saved.reportId(), saved.jobId(), null));
    }

    public SalesReportObservationInfo classifyScheduledJob(SalesReportPeriod period, Optional<JobSystemObservation> scheduledJob) {
        return scheduledJob
            .map(job -> new SalesReportObservationInfo(period,
                job.status().isActive() ? Status.IN_PROGRESS : Status.FINISHED_WITHOUT_REPORT, null, job.jobId(), null))
            .orElseGet(() -> new SalesReportObservationInfo(period, Status.NOT_RUN, null, null, null));
    }

    /** 최근순으로 읽으면서 성공 result가 덮는 날짜만 그보다 앞선 실패에서 제외한다. */
    public Optional<SalesReportObservationInfo> findUnresolvedSourceFailure(SalesReportPeriod period, List<JobSystemObservation> newestFirst) {
        Set<LocalDate> successfulDates = new HashSet<>();
        for (JobSystemObservation job : newestFirst) {
            if (job.status() == JobStatus.SUCCEEDED) {
                addSuccessfulDates(job.resultJson(), successfulDates);
                continue;
            }
            LocalDate date = failureDate(job);
            if (date != null && !date.isBefore(period.startDate()) && !date.isAfter(period.endDate()) && !successfulDates.contains(date)) {
                return Optional.of(new SalesReportObservationInfo(period, Status.SOURCE_UNAVAILABLE, null, job.jobId(), date));
            }
        }
        return Optional.empty();
    }

    private static LocalDate failureDate(JobSystemObservation job) {
        String message = job.errorMessage();
        if (job.status() == JobStatus.CANCELLED || !SalesReportRemoteFailure.Code.SALES_REPORT_SOURCE_UNAVAILABLE.name().equals(job.errorCode())
            || message == null || !message.startsWith(FAILURE_DATE_PREFIX)) {
            return null;
        }
        return parseDate(message.substring(FAILURE_DATE_PREFIX.length()));
    }

    private void addSuccessfulDates(String resultJson, Set<LocalDate> successfulDates) {
        if (resultJson == null) {
            return;
        }
        try {
            var result = mapper.readTree(resultJson);
            if (result == null || !result.isObject()) {
                return;
            }

            var count = result.path("processedDays");
            LocalDate from = parseDate(result.path("fromDate").stringValue());
            LocalDate to = parseDate(result.path("toDate").stringValue());
            if (from == null || to == null || !count.isIntegralNumber() || !count.canConvertToInt()) {
                return;
            }
            int processedDays = count.intValue();
            if (processedDays >= 1 && processedDays <= SalesReportProperties.MAX_RECOMPUTE_DAYS
                && ChronoUnit.DAYS.between(from, to) + 1 == processedDays) {
                from.datesUntil(to.plusDays(1)).forEach(successfulDates::add);
            }
        } catch (JacksonException ignored) {
            // 읽을 수 없는 결과로 앞선 원천 실패를 해소하지 않는다.
        }
    }

    private static LocalDate parseDate(String value) {
        if (value == null || !DATE_FORMAT.matcher(value).matches()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            return null;
        }
    }
}
