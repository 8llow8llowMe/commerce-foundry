package com.commercefoundry.domainlayer.multipartupload.adapter.out.event;

import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadScanEventPort;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadScanEventAdapter implements MultipartUploadScanEventPort {
    private final EventPublisher eventPublisher;

    @Override
    public void requestScan(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes) {
        var payload = new ScanRequest(sessionId, objectKey, expectedContentType, expectedBytes);
        eventPublisher.publish(new DomainEvent("multipart-upload", sessionId.toString(), "multipart-upload-scan-requested", 1, payload));
    }

    public record ScanRequest(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes) {
    }
}
