package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobExecution;
import com.commercefoundry.domainlayer.job.domain.model.JobExecutionException;
import com.commercefoundry.domainlayer.job.domain.model.JobHandler;
import com.commercefoundry.domainlayer.job.domain.model.JobHandlerOptions;
import com.commercefoundry.domainlayer.job.domain.model.JobOutcome;
import com.commercefoundry.domainlayer.job.domain.model.JobResultContent;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Source;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24DetailImageSourceQueryPort.Sources;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Failed;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Review;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Staged;
import com.commercefoundry.domainlayer.migration.application.service.processor.Cafe24DetailImageTransferResult.Truncated;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.principal.AdminPermission;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * #678 D5 등록된 상품 본문의 외부 이미지를 비공개 준비 위치에 둔다. 공개 저장소와 상품 본문은 바꾸지 않는다.
 *
 * <p>키가 작업 아이디와 내용 해시라 다시 실행하면 이 작업의 기존 객체를 대조할 뿐이다. 원본별 실패는 결과에 남기고 작업은 성공으로 끝낸다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Cafe24DetailImageTransferJobProcessor implements JobHandler {

    public static final String TYPE = "CAFE24_DETAIL_IMAGE_TRANSFER";

    static final String REVIEW_FILE_NAME = "cafe24-detail-image-transfer.json";

    /** 원본이나 설정을 고치지 않아도 다음 시도에서 풀릴 수 있는 사유. */
    private static final Set<String> TRANSIENT_REASONS = Set.of(
        Cafe24ManagedImageFetchValidator.Reason.RESOLUTION_FAILED.name(),
        Cafe24ManagedImageFetchValidator.Reason.RESPONSE_UNAVAILABLE.name(),
        Cafe24ManagedImageFetchValidator.Reason.EXCHANGE_FAILED.name(),
        Cafe24ManagedImageStageProcessor.Reason.STORAGE_UNCONFIRMED.name());

    private final Cafe24DetailImageProperties properties;
    private final Cafe24DetailImageSourceQueryPort sourceQueryPort;
    private final Cafe24DetailImageStagingProcessor staging;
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
        return "카페24 상세 이미지 가져오기";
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

    /** 실행 상한은 기동 때 시간 예산과 대조한 값이다. */
    @Override
    public JobHandlerOptions options() {
        return new JobHandlerOptions(null, null, properties.maxRunDuration(), 1);
    }

    @Override
    public JobOutcome execute(JobExecution execution) {
        try {
            var payload = Cafe24DetailImageTransferJobPayload.read(mapper, execution.payloadJson());
            if (!staging.enabled()) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
            }
            execution.checkpoint(5, "상품 본문의 이미지 확인 중");
            return transfer(execution, sourceQueryPort.findSources(payload.productId()));
        } catch (MigrationException exception) {
            MigrationErrorCode code = exception.getErrorCode();
            boolean retryable = code == MigrationErrorCode.DETAIL_IMAGE_SOURCES_UNAVAILABLE || code == MigrationErrorCode.DETAIL_IMAGE_NOTHING_STAGED;
            throw new JobExecutionException(code.getCode(), retryable, code.getMessage());
        }
    }

    private JobOutcome transfer(JobExecution execution, Sources found) {
        List<Source> targets = found.sources().stream().limit(properties.maxSources()).toList();
        // 첫 저장 전에 찍는다. 보관 기간이 실제 저장보다 늦게 시작하지 않게 한다.
        Instant stagedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        var transfer = staging.open(execution.jobId(), targets.stream().map(Source::url).toList());
        List<Staged> staged = new ArrayList<>();
        List<Failed> failed = new ArrayList<>();
        List<Review.Item> items = new ArrayList<>();
        for (Source target : targets) {
            int no = items.size() + 1;
            // 원본마다 취소 · 임차 상실 · 실행 시간 초과를 받는다. 이미 준비한 객체는 비공개로 남고 버킷의 수명 규칙이 지운다.
            execution.checkpoint(10 + 80 * (no - 1) / targets.size(), "이미지 " + no + "/" + targets.size() + " 준비 중");
            var one = transfer.transfer(List.of(target.url()));
            var image = one.staged().get(target.url());
            if (image != null) {
                staged.add(new Staged(target.sha256(), image.storageKey()));
                items.add(new Review.Item(no, "STAGED", target.sha256(), target.url(), image.storageKey(), null, null));
            } else {
                var failure = one.failed().get(target.url());
                failed.add(new Failed(target.sha256(), failure.step().name(), failure.reason()));
                items.add(new Review.Item(no, "FAILED", target.sha256(), target.url(), null, failure.step().name(), failure.reason()));
            }
        }
        if (staged.isEmpty() && !failed.isEmpty() && failed.stream().allMatch(failure -> TRANSIENT_REASONS.contains(failure.reason()))) {
            log.warn("cafe24 detail images not staged. jobId={}, productId={}, failures={}", execution.jobId(), found.productId(),
                failed.stream().collect(Collectors.groupingBy(failure -> failure.step() + "." + failure.reason(), TreeMap::new, Collectors.counting())));
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_NOTHING_STAGED);
        }
        execution.checkpoint(95, "준비 " + staged.size() + "건 · 실패 " + failed.size() + "건, 결과 정리 중");
        log.info("cafe24 detail images staged. jobId={}, productId={}, version={}, staged={}, failed={}, skipped={}",
            execution.jobId(), found.productId(), found.version(), staged.size(), failed.size(), found.sources().size() - targets.size());
        return outcome(found, stagedAt, new Truncated(found.truncated(), targets.size() < found.sources().size()), staged, failed, items);
    }

    private JobOutcome outcome(Sources found, Instant stagedAt, Truncated truncated, List<Staged> staged, List<Failed> failed, List<Review.Item> items) {
        String productId = Long.toString(found.productId());
        String json = mapper.writeValueAsString(new Cafe24DetailImageTransferResult(
            Cafe24DetailImageTransferResult.SCHEMA_VERSION, productId, found.version(), stagedAt, staged, failed, truncated));
        byte[] review = mapper.writeValueAsBytes(
            new Review(Cafe24DetailImageTransferResult.SCHEMA_VERSION, productId, found.version(), truncated, items));
        return new JobOutcome(json, new JobResultContent(REVIEW_FILE_NAME, "application/json", review, true));
    }
}
