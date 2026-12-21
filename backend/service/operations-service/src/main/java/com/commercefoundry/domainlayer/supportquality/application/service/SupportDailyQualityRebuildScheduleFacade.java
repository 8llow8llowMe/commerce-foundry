package com.commercefoundry.domainlayer.supportquality.application.service;

import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildPayload;
import com.commercefoundry.domainlayer.supportquality.application.port.in.SupportDailyQualityRebuildScheduleUseCase;
import com.commercefoundry.domainlayer.supportquality.application.service.processor.SupportDailyQualityRebuildJobProcessor;
import com.commercefoundry.domainlayer.supportquality.config.SupportQualityScheduleConfig;
import com.commercefoundry.global.properties.JobProperties;
import java.time.Clock;
import java.time.ZoneId;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class SupportDailyQualityRebuildScheduleFacade implements SupportDailyQualityRebuildScheduleUseCase {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String TYPE = SupportDailyQualityRebuildJobProcessor.TYPE;

    private final JobSchedulePlannerProcessor jobPlanner;
    private final JobProperties.Planner planner;
    private final SupportQualityScheduleConfig.Schedule properties;
    private final JobProperties.Planner.Schedule daily;
    private final Clock clock;
    private final ObjectMapper mapper;

    public SupportDailyQualityRebuildScheduleFacade(
        JobSchedulePlannerProcessor jobPlanner, JobProperties jobProperties, SupportQualityScheduleConfig.Schedule properties,
        Clock clock, ObjectMapper mapper
    ) {
        this.jobPlanner = jobPlanner;
        this.planner = jobProperties.planner();
        this.properties = properties;
        if (planner.enabled() && planner.schedules().stream().anyMatch(entry -> TYPE.equals(entry.type()))) {
            throw new IllegalStateException("operations.jobs.planner.schedules 에서 SUPPORT_DAILY_QUALITY_REBUILD 항목을 제거해 주세요.");
        }
        this.daily = new JobProperties.Planner.Schedule(TYPE, JobProperties.Planner.Cadence.DAILY, properties.dailyAt(), SEOUL, null, null, null, 0);
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public boolean registerDue() {
        if (!properties.enabled() || !planner.enabled()) {
            return false;
        }
        return jobPlanner.latestScheduledAt(daily, clock.instant())
            .flatMap(asOf -> {
                var metricDate = asOf.atZone(SEOUL).toLocalDate().minusDays(1);
                var payload = new SupportDailyQualityRebuildPayload(metricDate, asOf);
                return jobPlanner.registerOnce(new JobRequest(
                    TYPE, mapper.writeValueAsString(payload), "support-daily-quality:" + metricDate, null, daily.priority(), asOf
                ));
            })
            .orElse(false);
    }
}
