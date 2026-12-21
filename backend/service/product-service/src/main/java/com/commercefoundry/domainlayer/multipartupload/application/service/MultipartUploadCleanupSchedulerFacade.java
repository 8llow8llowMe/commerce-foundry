package com.commercefoundry.domainlayer.multipartupload.application.service;

import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadCleanupSchedulerUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MultipartUploadCleanupSchedulerFacade implements MultipartUploadCleanupSchedulerUseCase {
    private final MultipartUploadProcessor processor;

    @Override
    // Abort와 HEAD를 호출할 때 DB 트랜잭션을 유지하지 않는다.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void cleanupExpired() {
        processor.cleanupExpired();
    }
}
