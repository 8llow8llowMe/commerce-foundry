package com.commercefoundry.domainlayer.supportquality.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildPayload;
import com.commercefoundry.domainlayer.supportquality.application.model.SupportDailyQualityRebuildRemoteFailure;
import com.commercefoundry.domainlayer.supportquality.application.port.out.SupportDailyQualityRebuildPort;
import com.commercefoundry.domainlayer.supportquality.config.SupportQualityScheduleConfig;
import com.commercefoundry.security.principal.AdminPermission;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class SupportDailyQualityRebuildJobProcessor implements JobHandler {

    public static final String TYPE = "SUPPORT_DAILY_QUALITY_REBUILD";

    private final SupportDailyQualityRebuildPort rebuildPort;
    private final SupportQualityScheduleConfig.Schedule properties;
    private final ObjectMapper mapper;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.CS_READ;
    }

    @Override
    public String displayName() {
        return "일별 상담 품질 지표 재집계";
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        if (!properties.enabled()) {
            throw new JobExecutionException("SUPPORT_QUALITY_REBUILD_DISABLED", false);
        }
        var payload = readPayload(execution.payloadJson());
        execution.checkpoint(10, "일별 상담 품질 지표 재집계 중");
        try {
            rebuildPort.rebuild(payload);
        } catch (SupportDailyQualityRebuildRemoteFailure failure) {
            throw new JobExecutionException(failure.errorCode(), failure.retryable());
        }
        execution.checkpoint(100, "일별 상담 품질 지표 재집계 완료");
        return JobOutcome.empty();
    }

    private SupportDailyQualityRebuildPayload readPayload(String json) {
        try {
            var payload = mapper.readValue(json, SupportDailyQualityRebuildPayload.class);
            if (payload != null) {
                return payload;
            }
        } catch (JacksonException ignored) {
            // 작업 원문이나 Jackson 원인을 실패에 싣지 않는다.
        }
        throw new JobExecutionException("SUPPORT_QUALITY_REBUILD_INVALID_PAYLOAD", false);
    }
}
