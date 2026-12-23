package com.commercefoundry.domainlayer.multipartupload.application.port.out;

import java.util.UUID;

public interface MultipartUploadScanEventPort {
    void requestScan(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes);
}
