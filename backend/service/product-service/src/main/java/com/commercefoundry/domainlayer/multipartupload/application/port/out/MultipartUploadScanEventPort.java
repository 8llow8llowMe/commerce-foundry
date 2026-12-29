package com.commercefoundry.domainlayer.multipartupload.application.port.out;

import java.time.Instant;
import java.util.UUID;

public interface MultipartUploadScanEventPort {
    UUID requestScan(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes);

    void recordResult(UUID requestEventId, Instant processedAt);
}
