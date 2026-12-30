package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageReplacementPort.Approval;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Source;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Sources;
import com.commercefoundry.domainlayer.migration.application.service.Cafe24DetailImageApplyExecutionFacade;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImagePromotionProcessor.State;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * #678 D5 승인한 이미지를 비공개 위치에서 공개 키로 옮긴 뒤 등록된 상품의 현재 본문에 반영한다.
 *
 * <p>필요한 이미지가 모두 공개 키에 놓인 뒤에만 교체를 보낸다. 도중에 멈추거나 교체가 실패해도 옮긴 이미지는 지우지 않는다. 승인된 내용이고 다른 상품이 같은 키를 쓸 수 있다.
 *
 * <p>시도마다 상품 버전을 새로 읽고 같은 승인을 보낸다. 이미 바뀐 참조는 product-service 가 0건으로 끝내므로 응답을 잃은 뒤 다시 보내도 된다.
 * 승인한 해시가 원본 목록에 없다는 것으로 "이미 반영됨"을 추론하지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Cafe24DetailImageApplyJobProcessor implements JobHandler {

    public static final String TYPE = "CAFE24_DETAIL_IMAGE_APPLY";

    /** 상품 버전과 저장소부터 다시 읽으면 풀릴 수 있는 실패. */
    private static final Set<MigrationErrorCode> RETRYABLE = EnumSet.of(MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE,
        MigrationErrorCode.DETAIL_IMAGE_REPLACEMENT_UNAVAILABLE, MigrationErrorCode.DETAIL_IMAGE_PRODUCT_CHANGED,
        MigrationErrorCode.DETAIL_IMAGE_PROMOTION_UNAVAILABLE);

    private final Cafe24DetailImageProperties properties;
    private final Cafe24DetailImageSourceQueryPort sourceQueryPort;
    private final Cafe24DetailImageReplacementPort replacementPort;
    private final Cafe24DetailImagePromotionProcessor promotions;
    private final Cafe24DetailImageApplyExecutionFacade state;
    private final ObjectMapper mapper;
    private final Clock clock;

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

    /** 실행 상한은 기동 때 승격 시간 예산과 대조한 값이다. product-service 는 교체의 동시 실행 수를 제한하지 않는다. 여기서 막는 것은 인스턴스 하나 안의 동시 실행이다. */
    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, null, properties.applyMaxRunDuration(), 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        try {
            var payload = Cafe24DetailImageApplyJobPayload.read(mapper, execution.payloadJson());
            if (!promotions.enabled()) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
            }
            if (properties.stagingExpired(payload.stagedAt(), clock.instant())) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
            }
            return apply(execution, payload);
        } catch (MigrationException exception) {
            MigrationErrorCode code = exception.getErrorCode();
            throw new JobExecutionException(code.getCode(), RETRYABLE.contains(code), code.getMessage());
        }
    }

    private JobOutcome apply(JobExecution execution, Cafe24DetailImageApplyJobPayload payload) {
        execution.checkpoint(5, "상품 본문 확인 중");
        Sources found = sourceQueryPort.findSources(payload.productId());
        int promoted = promote(execution, payload.transferJobId(), storageKeysToPublish(found, payload.approvals()));
        // 취소를 확인하는 마지막 지점이다. 교체가 성공한 뒤 다시 확인하면 바뀐 본문이 취소로 기록된다.
        execution.checkpoint(90, "승인한 이미지 " + payload.approvals().size() + "건 반영 중");
        state.requireStillWanted(execution);
        var replaced = replacementPort.replace(payload.productId(), found.version(), payload.approvals());
        log.info("cafe24 detail images applied. jobId={}, productId={}, version={}, replaced={}, unresolved={}, unconfirmed={}, sanitized={}",
            execution.jobId(), payload.productId(), replaced.version(), replaced.replaced(), replaced.unresolved(), replaced.unconfirmed(), replaced.sanitized());
        if (replaced.replaced() == 0 && replaced.unconfirmed() > 0) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_OBJECTS_UNCONFIRMED);
        }
        return new JobOutcome(mapper.writeValueAsString(new Cafe24DetailImageApplyResult(Cafe24DetailImageApplyResult.SCHEMA_VERSION,
            Long.toString(payload.productId()), Long.toString(payload.transferJobId()), replaced.version(), replaced.replaced(),
            replaced.replacedImages(), replaced.unresolved(), replaced.unconfirmed(), replaced.sanitized(), promoted)));
    }

    /**
     * 지금 본문에 남아 있는 원본의 승인만 공개한다. 이 버전의 교체가 바꿀 수 있는 참조는 원본 목록과 같은 규칙을 지나므로 빠뜨리는 이미지가 없다.
     * 목록이 잘렸으면 남아 있는지 알 수 없어 전부 공개한다. 목록에 없다는 것은 공개하지 않을 이유일 뿐 이미 반영됐다는 근거가 아니다.
     */
    private static List<String> storageKeysToPublish(Sources found, List<Approval> approvals) {
        Set<String> remaining = found.sources().stream().map(Source::sha256).collect(Collectors.toSet());
        return approvals.stream().filter(approval -> found.truncated() || remaining.contains(approval.sourceSha256()))
            .map(Approval::storageKey).distinct().toList();
    }

    /** 모든 위치를 먼저 확인한다. 원본이 하나라도 없으면 아무것도 공개하지 않는다. */
    private int promote(JobExecution execution, long transferJobId, List<String> storageKeys) {
        execution.checkpoint(10, "이미지 " + storageKeys.size() + "건 저장 위치 확인 중");
        var promotion = promotions.open(transferJobId);
        List<String> staged = new ArrayList<>();
        for (String storageKey : storageKeys) {
            State state = promotion.locate(storageKey);
            if (state == State.MISSING) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGED_OBJECT_MISSING);
            }
            if (state == State.STAGED) {
                staged.add(storageKey);
            }
        }
        for (int index = 0; index < staged.size(); index++) {
            // 여기서 멈추면 앞에서 옮긴 이미지는 공개로 남는다. 다시 등록하면 남은 것만 옮긴다.
            execution.checkpoint(20 + 70 * index / staged.size(), "이미지 " + (index + 1) + "/" + staged.size() + " 공개 중");
            state.requireStillWanted(execution);
            // 쓴 뒤의 대조가 실패해도 객체는 남을 수 있어 쓰기 전에 기록한다.
            log.info("cafe24 detail image promoting. jobId={}, storageKey={}", execution.jobId(), staged.get(index));
            promotion.publish(staged.get(index));
        }
        return staged.size();
    }
}
