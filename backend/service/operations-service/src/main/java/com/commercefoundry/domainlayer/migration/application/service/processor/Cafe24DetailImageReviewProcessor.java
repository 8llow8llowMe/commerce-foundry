package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.JobSucceededResult;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.domainlayer.migration.application.info.Cafe24DetailImageReviewInfo;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort;
import com.commercefoundry.domainlayer.migration.application.port.out.Cafe24StagedImageStoragePort.SignedView;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import com.commercefoundry.storage.image.ImageFormat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** 승인 전에 운영자가 저장된 비공개 이미지를 직접 볼 주소를 만든다. 서명은 로컬 계산이고 저장소를 부르지 않는다. */
@Slf4j
@Component
public class Cafe24DetailImageReviewProcessor {

    public static final String AUDIT_ACTION = "CAFE24_DETAIL_IMAGE_VIEW";

    private final Cafe24DetailImageProperties properties;
    private final Cafe24StagedImageStoragePort storage;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Autowired
    public Cafe24DetailImageReviewProcessor(Cafe24DetailImageProperties properties, ObjectProvider<Cafe24StagedImageStoragePort> storage,
                                            ObjectMapper mapper, Clock clock) {
        this(properties, storage.getIfAvailable(), mapper, clock);
    }

    /** @param storage 기능이 꺼져 있으면 null */
    Cafe24DetailImageReviewProcessor(Cafe24DetailImageProperties properties, Cafe24StagedImageStoragePort storage, ObjectMapper mapper, Clock clock) {
        this.properties = properties;
        this.storage = storage;
        this.mapper = mapper;
        this.clock = clock;
    }

    public void requireEnabled() {
        if (!properties.enabled() || storage == null) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
        }
    }

    /**
     * 준비된 이미지 전부의 주소를 만든다. 하나라도 만들지 못하면 아무것도 돌려주지 않는다. 주소는 보관 기한을 넘겨 살아 있지 않다.
     *
     * @param transfer 성공한 취득 작업의 결과. 없는 작업 · 다른 종류 · 끝나지 않았거나 실패한 작업은 모두 비어 있다
     */
    public Cafe24DetailImageReviewInfo sign(long transferJobId, Optional<JobSucceededResult> transfer) {
        var result = Cafe24DetailImageTransferResult.read(mapper,
            transfer.orElseThrow(() -> new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_NOT_FOUND)).resultJson());
        if (result.staged().isEmpty()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_NOTHING_TO_APPLY);
        }
        Instant now = clock.instant();
        Duration remaining = properties.stagingRemaining(result.stagedAt(), now);
        long seconds = Math.min(Cafe24StagedImageStoragePort.MAX_VIEW_TTL.toSeconds(), remaining.toSeconds());
        if (seconds < 1) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
        }
        Instant expiresAt = null;
        List<Cafe24DetailImageReviewInfo.Image> images = new ArrayList<>();
        for (var image : result.staged()) {
            String contentType = contentTypeOf(image.storageKey());
            SignedView view = signed(Cafe24ManagedImageStageProcessor.stagedKey(transferJobId, image.storageKey()), contentType, Duration.ofSeconds(seconds));
            // 앞 이미지에 서명하는 동안 시각이 지나 기한을 넘긴 주소는 내보내지 않는다.
            if (Duration.between(now, view.expiresAt()).compareTo(remaining) > 0) {
                throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_STAGING_EXPIRED);
            }
            expiresAt = expiresAt == null || view.expiresAt().isBefore(expiresAt) ? view.expiresAt() : expiresAt;
            images.add(new Cafe24DetailImageReviewInfo.Image(image.sourceSha256(), contentType, view.url()));
        }
        return new Cafe24DetailImageReviewInfo(transferJobId, expiresAt, List.copyOf(images));
    }

    public void audited(long transferJobId, long actorMemberId, boolean issued) {
        AdminAuditLog.write(AUDIT_ACTION, actorMemberId, AdminAuditLog.target("transfer-job", transferJobId), issued);
    }

    private SignedView signed(String key, String contentType, Duration ttl) {
        try {
            return storage.signView(key, contentType, ttl);
        } catch (RuntimeException failure) {
            log.warn("cafe24 detail image view signing failed. causeType={}", failure.getClass().getSimpleName());
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_VIEW_UNAVAILABLE);
        }
    }

    /** 취득 결과를 읽을 때 확장자를 이미 확인했다. 저장할 때도 이 확장자의 형식으로만 저장한다. */
    private static String contentTypeOf(String storageKey) {
        return Arrays.stream(ImageFormat.values()).filter(format -> storageKey.endsWith("." + format.extension()))
            .map(ImageFormat::contentType).findFirst().orElseThrow();
    }
}
