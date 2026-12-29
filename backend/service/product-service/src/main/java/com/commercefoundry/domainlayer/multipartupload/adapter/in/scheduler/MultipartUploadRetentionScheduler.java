package com.commercefoundry.domainlayer.multipartupload.adapter.in.scheduler;

import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadRetentionUseCase;
import com.commercefoundry.global.properties.MultipartUploadRetentionProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {
    "commerce.messaging.enabled", "multipart-upload.enabled", "multipart-upload.scan-result-enabled", MultipartUploadRetentionProperties.ENABLED
})
public class MultipartUploadRetentionScheduler {

    private final MultipartUploadRetentionUseCase useCase;

    @Scheduled(scheduler = "multipartUploadRetentionTaskScheduler", initialDelayString = "PT30S", fixedDelayString = "PT30S")
    public void releaseQuarantine() {
        try {
            useCase.releaseDueQuarantine();
        } catch (RuntimeException exception) {
            log.warn("멀티파트 격리 원본 회수 실패 errorType={}", exception.getClass().getSimpleName());
        }
    }
}
