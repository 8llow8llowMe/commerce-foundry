package com.commercefoundry.domainlayer.multipartupload.application.port.in;

public interface MultipartUploadCleanupSchedulerUseCase {

    void cleanupExpired();
}
