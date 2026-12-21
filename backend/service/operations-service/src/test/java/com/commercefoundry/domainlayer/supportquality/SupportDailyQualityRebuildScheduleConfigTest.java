package com.commercefoundry.domainlayer.supportquality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.commercefoundry.domainlayer.job.application.service.processor.JobHandlerProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSchedulePlannerProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.support.JobFixtures;
import com.commercefoundry.domainlayer.supportquality.adapter.in.scheduler.SupportDailyQualityRebuildScheduler;
import com.commercefoundry.domainlayer.supportquality.application.port.in.SupportDailyQualityRebuildScheduleUseCase;
import com.commercefoundry.domainlayer.supportquality.application.port.out.SupportDailyQualityRebuildPort;
import com.commercefoundry.domainlayer.supportquality.application.service.SupportDailyQualityRebuildScheduleFacade;
import com.commercefoundry.domainlayer.supportquality.application.service.processor.SupportDailyQualityRebuildJobProcessor;
import com.commercefoundry.domainlayer.supportquality.config.SupportQualityScheduleConfig;
import com.commercefoundry.global.properties.JobProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class SupportDailyQualityRebuildScheduleConfigTest {

    private static final String TYPE = SupportDailyQualityRebuildJobProcessor.TYPE;
    private final JobSchedulePlannerProcessor planner = mock(JobSchedulePlannerProcessor.class);
    private final SupportDailyQualityRebuildPort support = mock(SupportDailyQualityRebuildPort.class);

    @Test
    void defaultOffSuppressesPlannerAndOutboundButKeepsExistingJobsReadable() {
        runner(JobFixtures.properties()).withPropertyValues("operations.jobs.planner.enabled=true").run(context -> {
            assertThat(context).doesNotHaveBean(SupportDailyQualityRebuildScheduler.class);
            assertThat(context.getBean(SupportQualityScheduleConfig.Schedule.class).dailyAt()).isEqualTo(LocalTime.of(0, 5));
            assertThat(context.getBean(SupportDailyQualityRebuildScheduleUseCase.class).registerDue()).isFalse();
            var handlers = context.getBean(JobHandlerProcessor.class);
            assertThat(handlers.readableTypes(Set.of(AdminPermission.CS_READ))).containsExactly(TYPE);
            assertThat(handlers.readableTypes(Set.of(AdminPermission.REPORT_READ))).isEmpty();
            assertThatThrownBy(() -> handlers.find(TYPE).orElseThrow().handler().execute(mock(JobExecution.class)))
                .isInstanceOfSatisfying(JobExecutionException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo("SUPPORT_QUALITY_REBUILD_DISABLED");
                    assertThat(failure.isRetryable()).isFalse();
                });
            verifyNoInteractions(planner, support);
        });
    }

    @Test
    void featureOptInRespectsGlobalPlannerSwitch() {
        runner(properties(false, List.of())).withPropertyValues(
            "operations.support-quality.schedule.enabled=true", "operations.jobs.planner.enabled=false"
        ).run(context -> {
            assertThat(context).doesNotHaveBean(SupportDailyQualityRebuildScheduler.class);
            assertThat(context.getBean(SupportDailyQualityRebuildScheduleUseCase.class).registerDue()).isFalse();
            verifyNoInteractions(planner, support);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void activeGlobalPlannerRejectsAStaticEntryForTheFeatureJobType(boolean enabled) {
        var entry = new JobProperties.Planner.Schedule(TYPE, JobProperties.Planner.Cadence.DAILY, LocalTime.of(0, 5),
            ZoneId.of("Asia/Seoul"), null, null, null, 0);
        runner(properties(true, List.of(entry))).withPropertyValues(
            "operations.support-quality.schedule.enabled=" + enabled, "operations.jobs.planner.enabled=true"
        ).run(context -> assertThat(context.getStartupFailure()).hasRootCauseMessage(
            "operations.jobs.planner.schedules 에서 SUPPORT_DAILY_QUALITY_REBUILD 항목을 제거해 주세요."
        ));
    }

    private ApplicationContextRunner runner(JobProperties properties) {
        return new ApplicationContextRunner()
            .withUserConfiguration(SupportQualityScheduleConfig.class, SupportDailyQualityRebuildScheduleFacade.class,
                SupportDailyQualityRebuildScheduler.class, SupportDailyQualityRebuildJobProcessor.class, JobHandlerProcessor.class)
            .withBean(JobProperties.class, () -> properties)
            .withBean(JobSchedulePlannerProcessor.class, () -> planner)
            .withBean(SupportDailyQualityRebuildPort.class, () -> support)
            .withBean(Clock.class, Clock::systemUTC)
            .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());
    }

    private static JobProperties properties(boolean enabled, List<JobProperties.Planner.Schedule> schedules) {
        var defaults = JobFixtures.properties();
        var planner = defaults.planner();
        return new JobProperties(defaults.worker(), defaults.leaseSweep(), defaults.retry(), defaults.result(),
            new JobProperties.Planner(enabled, planner.initialDelay(), planner.fixedDelay(), planner.lockAtMost(), planner.catchUp(), schedules));
    }
}
