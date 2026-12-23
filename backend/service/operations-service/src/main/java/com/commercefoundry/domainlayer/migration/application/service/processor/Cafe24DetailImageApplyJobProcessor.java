package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * #678 D5 승인한 관리 이미지를 등록된 상품의 현재 본문에 반영한다.
 *
 * <p>시도마다 상품 버전을 새로 읽고 같은 승인을 보낸다. 이미 바뀐 참조는 product-service 가 0건으로 끝내므로 응답을 잃은 뒤 다시 보내도 된다.
 * 승인한 해시가 원본 목록에 없다는 것으로 "이미 반영됨"을 추론하지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Cafe24DetailImageApplyJobProcessor implements JobHandler {

    public static final String TYPE = "CAFE24_DETAIL_IMAGE_APPLY";

    /** 조회 한 번(읽기 10초)과 교체 한 번(읽기 100초)보다 넉넉한 상한. */
    static final Duration MAX_RUN_DURATION = Duration.ofMinutes(5);

    /** 상품 버전부터 다시 읽으면 풀릴 수 있는 실패. */
    private static final Set<MigrationErrorCode> RETRYABLE = EnumSet.of(MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE,
        MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED);

    private final Cafe24DetailImageProperties properties;
    private final Cafe24DetailImageSourceQueryPort sourceQueryPort;
    private final Cafe24DetailImageReplacementPort replacementPort;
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
        return "카페24 상세 이미지 반영";
    }

    @Override
    public String failureNotice(String errorCode) {
        return Arrays.stream(MigrationErrorCode.values()).filter(code -> code.getCode().equals(errorCode))
            .map(MigrationErrorCode::getMessage).findFirst().orElse(null);
    }

    /** product-service 는 교체의 동시 실행 수를 제한하지 않는다. 여기서 막는 것은 인스턴스 하나 안의 동시 실행이다. */
    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, null, MAX_RUN_DURATION, 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        try {
            var payload = Cafe24DetailImageApplyJobPayload.read(mapper, execution.payloadJson());
            if (!properties.enabled()) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
            }
            return apply(execution, payload);
        } catch (MigrationException exception) {
            MigrationErrorCode code = exception.getErrorCode();
            throw new JobExecutionException(code.getCode(), RETRYABLE.contains(code), code.getMessage());
        }
    }

    private JobOutcome apply(JobExecution execution, Cafe24DetailImageApplyJobPayload payload) {
        execution.checkpoint(10, "상품 본문 확인 중");
        long version = sourceQueryPort.findSources(payload.productId()).version();
        // 취소를 확인하는 마지막 지점이다. 교체가 성공한 뒤 다시 확인하면 바뀐 본문이 취소로 기록된다.
        execution.checkpoint(40, "승인한 이미지 " + payload.approvals().size() + "건 반영 중");
        var replaced = replacementPort.replace(payload.productId(), version, payload.approvals());
        log.info("cafe24 detail images applied. jobId={}, productId={}, version={}, replaced={}, unresolved={}, unconfirmed={}, sanitized={}",
            execution.jobId(), payload.productId(), replaced.version(), replaced.replaced(), replaced.unresolved(), replaced.unconfirmed(), replaced.sanitized());
        if (replaced.replaced() == 0 && replaced.unconfirmed() > 0) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED);
        }
        return new JobOutcome(mapper.writeValueAsString(new Cafe24DetailImageApplyResult(Cafe24DetailImageApplyResult.SCHEMA_VERSION,
            Long.toString(payload.productId()), Long.toString(payload.transferJobId()), replaced.version(), replaced.replaced(),
            replaced.unresolved(), replaced.unconfirmed(), replaced.sanitized())));
    }
}
