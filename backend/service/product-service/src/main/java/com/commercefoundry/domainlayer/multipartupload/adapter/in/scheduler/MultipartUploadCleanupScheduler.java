package com.commercefoundry.domainlayer.multipartupload.adapter.in.scheduler;

import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadCleanupSchedulerUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "multipart-upload", name = "enabled", havingValue = "true")
public class MultipartUploadCleanupScheduler {
    private final MultipartUploadCleanupSchedulerUseCase useCase;

    @Scheduled(scheduler = "multipartUploadTaskScheduler", initialDelayString = "PT30S", fixedDelayString = "PT30S")
    public void cleanup() {
        try {
            useCase.cleanupExpired();
        } catch (RuntimeException exception) {
            log.warn("멀티파트 업로드 정리 조회 실패 errorType={}", exception.getClass().getSimpleName());
        }
    }
}
