package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobRequesterAccess;
import com.commercefoundry.domainlayer.job.domain.model.JobResultContent;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.domain.model.Cafe24ProductColumns;
import com.commercefoundry.domainlayer.migration.domain.model.WeightUnit;
import com.commercefoundry.security.principal.AdminPermission;
import java.io.ByteArrayInputStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;

@Component
@RequiredArgsConstructor
public class Cafe24ProductPreflightJobProcessor implements JobHandler {

    public static final String TYPE = JobRequesterAccess.CAFE24_PRODUCT_PREFLIGHT;
    private static final int MAX_ROWS = 1_000;
    private static final Cafe24ProductColumns SYNTHETIC_V1 =
        new Cafe24ProductColumns("productCode", "name", "salePrice", "listPrice", "weight", WeightUnit.GRAM, "hsCode");

    private final Cafe24PreflightInputProcessor input;
    private final Cafe24ProductPreflightProcessor preflight;
    private final ObjectMapper mapper;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public AdminPermission permission() {
        return AdminPermission.CATALOG_READ;
    }

    @Override
    public String displayName() {
        return "카페24 상품 사전 검증";
    }

    @Override
    public String failureNotice(String errorCode) {
        for (MigrationErrorCode code : MigrationErrorCode.values()) {
            if (code.getCode().equals(errorCode)) {
                return code.getMessage();
            }
        }
        return null;
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        try {
            Cafe24PreflightJobPayload payload = readPayload(execution.payloadJson());
            execution.checkpoint(10, "비공개 입력 확인 중");
            input.requireFresh(payload.sourceId());
            byte[] bytes = input.load(payload);
            var report = preflight.validate(new ByteArrayInputStream(bytes), payload.encoding().charset(), SYNTHETIC_V1, MAX_ROWS);
            execution.checkpoint(90, "검증 결과 만드는 중");
            byte[] json = mapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsBytes(report);
            return new JobOutcome(null, new JobResultContent("cafe24-product-preflight.json", "application/json", json, true));
        } catch (MigrationException exception) {
            MigrationErrorCode code = exception.getErrorCode();
            throw new JobExecutionException(code.getCode(), code == MigrationErrorCode.SOURCE_STORAGE_UNAVAILABLE, code.getMessage());
        } catch (JacksonException exception) {
            MigrationErrorCode code = MigrationErrorCode.REGISTER_UNAVAILABLE;
            throw new JobExecutionException(code.getCode(), false, code.getMessage());
        }
    }

    private Cafe24PreflightJobPayload readPayload(String json) {
        Cafe24PreflightJobPayload payload = mapper.readValue(json, Cafe24PreflightJobPayload.class);
        if (payload == null || payload.memberId() < 1 || payload.sourceId() == null || payload.encoding() == null) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        input.parseSourceId(payload.sourceId().toString());
        return payload;
    }
}
